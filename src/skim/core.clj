(ns skim.core
  "Mozilla Readability algorithm + hickory to markdown conversion.
   Reads HTML, extracts main content, converts to markdown."
  (:require [hickory-bundle :as h]
            [clojure.zip :as zip]
            [clojure.string :as str]
            [babashka.http-client :as http]))

;; -- Regex patterns from Mozilla Readability ---------------------------------

(def unlikely-candidates
  #"(?i)-ad-|ai2html|banner|breadcrumbs|ccpa|combx|comment|community|cover-wrap|disqus|echobox|extra|footer|gdpr|gtag|googletag|header|legends|menu|related|remark|replies|rss|shoutbox|sidebar|skyscraper|social|sponsor|supplemental|ad-break|advertising|agegate|pagination|pager|popup|yom-remote")

(def ok-maybe-candidate
  #"(?i)and|article|body|column|content|main|mathjax|shadow")

(def positive-pattern
  #"(?i)article|body|content|entry|hentry|h-entry|main|page|pagination|post|text|blog|story")

(def negative-pattern
  #"(?i)-ad-|hidden|^hid$| hid$| hid |^hid |banner|ccpa|combx|comment|com-|contact|echobox|footer|gdpr|gtag|googletag|masthead|media|meta|outbrain|promo|related|scroll|share|shoutbox|sidebar|skyscraper|sponsor|shopping|tags|widget")

(def unlikely-roles #{"menu" "menubar" "complementary" "navigation" "alert" "alertdialog" "dialog"})

(def tags-to-score #{:section :h2 :h3 :h4 :h5 :h6 :p :td :pre})

(def tag-score-bonuses
  {:div 5, :pre 3, :td 3, :blockquote 3,
   :address -3, :ol -3, :ul -3, :dl -3, :dd -3, :dt -3, :li -3, :form -3,
   :h1 -5, :h2 -5, :h3 -5, :h4 -5, :h5 -5, :h6 -5, :th -5})

(def default-char-threshold 500)
(def default-n-top-candidates 5)
(def min-paragraph-chars 25)
(def ancestor-max-depth 5)

;; -- Node predicates ---------------------------------------------------------

(defn element-node?
  [node]
  (and (map? node) (= :element (:type node))))

(defn get-text
  "Recursively extract all text content from a hickory node."
  [node]
  (cond
    (string? node) node
    (map? node)
    (->> (:content node)
         (map get-text)
         (str/join))
    (coll? node)
    (->> node (map get-text) (str/join))
    :else ""))

(defn get-inner-text
  "Get text content, normalized (collapsed whitespace, trimmed)."
  [node]
  (str/replace (str/trim (get-text node)) #"\s+" " "))

(defn get-class-weight
  "Calculate class/id weight for a node (+25 for positive, -25 for negative)."
  [node]
  (let [attrs (:attrs node)
        class (:class attrs "")
        id (:id attrs "")
        match-str (str class " " id)
        score 0
        score (if (re-find negative-pattern match-str) (- score 25) score)
        score (if (re-find positive-pattern match-str) (+ score 25) score)]
    score))

(defn count-commas
  [text]
  (count (re-seq #"\u002C|\u060C|\uFE50|\uFE10|\uFE11|\u2E41|\u2E34|\u2E32|\uFF0C" text)))

(defn link-density
  "Calculate the ratio of link text to total text in a node."
  [node]
  (let [total-text (get-inner-text node)
        total-len (count total-text)]
    (if (zero? total-len)
      0.0
      (let [link-text-len
            (->> (tree-seq map? :content node)
                 (filter (fn [n] (and (element-node? n) (= :a (:tag n)))))
                 (map get-inner-text)
                 (map count)
                 (reduce + 0))]
        (double (/ link-text-len total-len))))))

;; -- Scoring helpers ---------------------------------------------------------

(defn- direct-text
  "Get only the direct text children of a node (not recursive)."
  [node]
  (->> (:content node)
       (filter string?)
       (map str/trim)
       (remove str/blank?)
       (str/join " ")))

(defn score-element-paragraph
  "Calculate paragraph-level content score for an element.
   Only scores elements in tags-to-score (p, td, pre, section, h2-h6).
   Uses direct text content only (not recursive) so container elements
   with no direct text don't get inflated scores."
  [node]
  (when (contains? tags-to-score (:tag node))
    (let [text (direct-text node)]
      (when (>= (count text) min-paragraph-chars)
        (let [base 1
              commas (count-commas text)
              length-bonus (min (quot (count text) 100) 3)]
          (+ base commas length-bonus))))))

(defn initialize-node-score
  "Initial tag + class weight score."
  [node]
  (let [tag (:tag node)
        tag-bonus (get tag-score-bonuses tag 0)
        class-weight (get-class-weight node)]
    (+ tag-bonus class-weight)))

;; -- Scoring: bottom-up recursive pass -----------------------------------------

(defn score-tree
  "Walk the tree bottom-up, compute readability scores, annotate each element
   with :readability/contentScore. Returns the annotated tree."
  [tree]
  (letfn [(walk [node]
            (cond
              (string? node)
              [node 0]

              (element-node? node)
              (let [content (:content node)
                    [new-content child-scores]
                    (if (seq content)
                      (let [results (mapv walk content)]
                        [(mapv first results)
                         (mapv second results)])
                      [[] []])
                    init-score (initialize-node-score node)
                    elem-score (score-element-paragraph node)
                    propagated (reduce + 0 (remove nil? child-scores))
                    total (+ init-score (or elem-score 0) propagated)
                    annotated (assoc node
                                     :readability/contentScore total
                                     :readability/elemScore (or elem-score 0)
                                     :content new-content)]
                [annotated elem-score])

              (map? node)
              (let [content (:content node)
                    [new-content _]
                    (if (seq content)
                      (let [results (mapv walk content)]
                        [(mapv first results)
                         (mapv second results)])
                      [[] []])]
                [(assoc node :content new-content) 0])

              :else
              [node 0]))]
    (first (walk tree))))

;; -- Pre-processing: remove unlikely candidates ------------------------------

(defn unlikely-candidate?
  [node]
  (when (element-node? node)
    (let [attrs (:attrs node)
          class (:class attrs "")
          id (:id attrs "")
          match-str (str class " " id)
          role (some-> attrs :role str/lower-case)]
      (and (or (and (re-find unlikely-candidates match-str)
                    (not (re-find ok-maybe-candidate match-str)))
               (and role (contains? unlikely-roles role)))
           (not= (:tag node) :body)
           (not= (:tag node) :a)))))

(defn remove-unlikely
  "Remove unlikely candidate subtrees from a hickory tree."
  [tree]
  (let [z (zip/zipper
           (fn [n] (or (string? n) (and (map? n) (seq (:content n)))))
           (fn [n] (if (string? n) [] (:content n)))
           (fn [n children]
             (if (string? n) n (assoc n :content (vec children))))
           tree)]
    (loop [loc z]
      (if (zip/end? loc)
        (zip/root loc)
        (let [node (zip/node loc)]
          (if (and (element-node? node) (unlikely-candidate? node))
            (recur (zip/remove loc))
            (recur (zip/next loc))))))))

;; -- Strip non-content tags --------------------------------------------------

(defn strip-tags
  "Remove script, style, and noscript elements from the tree."
  [tree]
  (let [z (zip/zipper
           (fn [n] (or (string? n) (and (map? n) (seq (:content n)))))
           (fn [n] (if (string? n) [] (:content n)))
           (fn [n children]
             (if (string? n) n (assoc n :content (vec children))))
           tree)]
    (loop [loc z]
      (if (zip/end? loc)
        (zip/root loc)
        (let [node (zip/node loc)]
          (if (and (element-node? node)
                   (#{:script :style :noscript} (:tag node)))
            (recur (zip/remove loc))
            (recur (zip/next loc))))))))

;; -- Candidate Selection ----------------------------------------------------- -----------------------------------------------------

(defn find-top-candidates
  ([tree] (find-top-candidates tree default-n-top-candidates))
  ([tree n]
   (let [scored (score-tree tree)
         elements (->> (tree-seq map? :content scored)
                       (filter element-node?))]
     (->> elements
          (map (fn [node]
                 (let [score (get node :readability/elemScore 0)
                       ld (link-density node)]
                   {:node node
                    :score score
                    :link-density ld
                    :adjusted-score (* score (- 1 ld))})))
          (sort-by :adjusted-score >)
          (take n)))))

(defn find-best-candidate
  "Returns {:node :score :adjusted-score :link-density}."
  [tree]
  (first (find-top-candidates tree)))

(defn- narrow-element?
  "Check if a tag is a leaf/narrow content element."
  [tag]
  (#{:p :li :td :pre :h1 :h2 :h3 :h4 :h5 :h6 :a :span :img :br :strong :em :b :i :code} tag))

(defn- climb-to-container
  "If node is a narrow element, walk up the tree to find a container
   with multiple meaningful children."
  [node tree]
  (if-not (narrow-element? (:tag node))
    node
    (let [z (zip/zipper
             (fn [n] (or (string? n) (and (map? n) (seq (:content n)))))
             (fn [n] (if (string? n) [] (:content n)))
             (fn [n children]
               (if (string? n) n (assoc n :content (vec children))))
             tree)
          target-text (get-inner-text node)
          target-tag (:tag node)
          prefix (subs target-text 0 (min 30 (count target-text)))
          found (loop [loc z]
                  (if (zip/end? loc)
                    nil
                    (let [n (zip/node loc)]
                      (if (and (element-node? n)
                               (= target-tag (:tag n))
                               (let [t (get-inner-text n)]
                                 (and (> (count t) 10)
                                      (str/includes? t prefix))))
                        loc
                        (recur (zip/next loc))))))]
      (if found
        (loop [loc found]
          (if-let [up (zip/up loc)]
            (let [parent (zip/node up)
                  elem-children (count (filter element-node? (:content parent)))]
              (if (and (> elem-children 1)
                       (not (narrow-element? (:tag parent)))
                       (not= (:tag parent) :body)
                       (not= (:tag parent) :html))
                (recur up)
                (zip/node loc)))
            (zip/node loc)))
        node))))

(defn- container-score
  "Score a container by the total text content of its paragraph-level
   descendants (p, td, pre) weighted by their elemScore. For containers
   with no scored descendants (e.g., br-separated text), fall back to
   total text length."
  [container]
  (let [scored-paragraphs
        (->> (tree-seq map? :content container)
             (filter element-node?)
             (filter #(contains? tags-to-score (:tag %)))
             (map #(get % :readability/elemScore 0))
             (reduce + 0))
        text-len (count (get-inner-text container))]
    (if (pos? scored-paragraphs)
      scored-paragraphs
      ;; Fallback: use text length scaled down to be comparable to elemScores
      (quot text-len 50))))

(defn- find-content-root
  "Find the best content container by looking at all elements and picking
   the one with the highest container-score. Prefers article > section > div > body."
  [tree]
  (let [scored (score-tree tree)
        elements (->> (tree-seq map? :content scored)
                      (filter element-node?)
                      (filter #(not (#{:html :body :head} (:tag %)))))
        scored (map (fn [el]
                      {:element el
                       :score (container-score el)
                       :tag (:tag el)})
                    elements)
        ;; Sort by score, then by tag preference
        tag-preference {:article 0, :section 1, :div 2, :main 3, :body 4}
        best (first (sort-by (fn [s] [(- (:score s))
                                      (get tag-preference (:tag s) 99)])
                             scored))]
    (when (and best (pos? (:score best)))
      (:element best))))

(defn extract-content
  "Extract the main content subtree as a hickory node.
   Finds the container element with the highest cumulative paragraph score,
   which naturally filters out isolated high-scoring elements like author bios."
  [tree]
  (or (find-content-root tree)
      ;; Fallback: use the old single-candidate approach
      (let [best (find-best-candidate tree)]
        (when-let [node (:node best)]
          (climb-to-container node tree)))))

;; -- Metadata Extraction -----------------------------------------------------

(defn extract-metadata
  [tree]
  (let [nodes (tree-seq map? :content tree)
        elements (filter element-node? nodes)
        title (->> elements (filter #(= :title (:tag %))) first get-text str/trim)
        h1-title (->> elements (filter #(= :h1 (:tag %))) first get-text str/trim)
        byline (->> elements
                    (filter #(and (= :meta (:tag %))
                                  (re-find #"(?i)(author|creator)"
                                           (str (get-in % [:attrs :name])
                                                (get-in % [:attrs :property])))))
                    first :attrs :content)
        description (->> elements
                         (filter #(and (= :meta (:tag %))
                                       (re-find #"(?i)(description)"
                                                (str (get-in % [:attrs :name])
                                                     (get-in % [:attrs :property])))))
                         first :attrs :content)
        first-p (->> elements (filter #(= :p (:tag %))) first get-inner-text)
        site-name (->> elements
                       (filter #(and (= :meta (:tag %))
                                     (re-find #"(?i)og:site_name"
                                              (str (get-in % [:attrs :property])))))
                       first :attrs :content)]
    {:title (or title h1-title)
     :byline byline
     :excerpt (or description first-p)
     :site-name site-name}))

;; -- Hickory to Markdown -----------------------------------------------------

(defn- md-link
  [text url]
  (if (and url (not= url "") (not (str/starts-with? url "javascript:")))
    (str "[" text "](" url ")")
    text))

(defn- md-image
  [alt url]
  (str "![" (or alt "") "](" (or url "") ")"))

(defn- heading-level
  [tag]
  (case tag
    :h1 1 :h2 2 :h3 3 :h4 4 :h5 5 :h6 6
    nil))

(defn- node-to-md
  "Convert a hickory node to markdown string."
  [node]
  (cond
    (string? node)
    (let [t (str/trim node)]
      (if (= t "") "" t))

    (not (element-node? node))
    ""

    :else
    (let [tag (:tag node)
          attrs (:attrs node)
          content (:content node)
          children-md (->> content
                           (map node-to-md)
                           (remove str/blank?)
                           (str/join "\n"))
          children-md (str/trim children-md)]
      (case tag
        ;; Headings
        (:h1 :h2 :h3 :h4 :h5 :h6)
        (let [level (heading-level tag)]
          (str (apply str (repeat level "#")) " " children-md "\n\n"))

        ;; Paragraphs
        :p
        (if (str/blank? children-md)
          ""
          (str children-md "\n\n"))

        ;; Line breaks
        :br
        "\n\n"

        ;; Bold
        (:b :strong)
        (if (str/blank? children-md) "" (str "**" children-md "**"))

        ;; Italic
        (:i :em)
        (if (str/blank? children-md) "" (str "*" children-md "*"))

        ;; Strikethrough
        (:s :strike :del)
        (if (str/blank? children-md) "" (str "~~" children-md "~~"))

        ;; Code
        :code
        (if (str/blank? children-md) "" (str "`" children-md "`"))

        ;; Links
        :a
        (let [href (:href attrs)]
          (md-link children-md href))

        ;; Images
        :img
        (md-image (:alt attrs "") (:src attrs ""))

        ;; Blockquote
        :blockquote
        (if (str/blank? children-md)
          ""
          (str (->> (str/split-lines children-md)
                    (map #(str "> " %))
                    (str/join "\n"))
               "\n\n"))

        ;; Unordered list
        :ul
        (if (str/blank? children-md)
          ""
          (str children-md "\n"))

        ;; Ordered list
        :ol
        (if (str/blank? children-md)
          ""
          (str children-md "\n"))

        ;; List item
        :li
        (str "- " children-md "\n")

        ;; Pre/code blocks
        :pre
        (if (str/blank? children-md)
          ""
          (str "```\n" children-md "\n```\n\n"))

        ;; Horizontal rule
        :hr
        "---\n\n"

        ;; Structural elements - just pass through children
        (:div :section :article :main :header :footer :nav :aside :figure :figcaption :span :time :address)
        (if (str/blank? children-md)
          ""
          (str children-md "\n\n"))

        ;; Skip these entirely
        (:script :style :noscript :svg :link :meta :template :slot :iframe
                 :form :input :textarea :select :button :canvas :video :audio :source)
        ""

        ;; Default: pass through children
        children-md))))

(defn hickory-to-markdown
  "Convert a hickory content subtree to markdown."
  [node]
  (-> (node-to-md node)
      (str/replace #"\n{3,}" "\n\n")
      str/trim))

;; -- Main pipeline -----------------------------------------------------------

(defn html->markdown
  "Full pipeline: HTML string to readability extraction to markdown.
   Returns {:title :byline :excerpt :content :site-name :markdown}."
  [html]
  (let [tree (-> html h/parse h/as-hickory)
        cleaned (-> tree strip-tags remove-unlikely)
        content (extract-content cleaned)
        metadata (extract-metadata tree)]
    (assoc metadata
           :content content
           :markdown (hickory-to-markdown content))))

(defn fetch-html
  "Fetch HTML from a URL with sensible defaults.
   Follows redirects, 10s timeout, throws on non-2xx."
  [url]
  (let [resp (http/get url {:throw false
                            :timeout 10000})]
    (if (<= 200 (:status resp) 299)
      (:body resp)
      (throw (ex-info (str "HTTP " (:status resp) " fetching " url)
                      {:status (:status resp)
                       :url url
                       :body (:body resp)})))))

(defn url->markdown
  "Fetch a URL and convert to markdown."
  [url]
  (html->markdown (fetch-html url)))
