(ns skim.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [hickory-bundle :as h]
            [skim.core :as r]))

;; -- Helpers -----------------------------------------------------------------

(defn html->tree [html]
  (-> html h/parse h/as-hickory))

;; -- Unit tests --------------------------------------------------------------

(deftest test-element-node-pred
  (testing "element-node? returns true for element maps"
    (is (r/element-node? {:type :element :tag :p :content ["text"]})))
  (testing "element-node? returns false for strings"
    (is (not (r/element-node? "hello"))))
  (testing "element-node? returns false for document maps"
    (is (not (r/element-node? {:type :document})))))

(deftest test-get-text
  (testing "extracts text from element tree"
    (is (= "hello world"
           (r/get-text {:type :element :tag :div
                        :content [{:type :element :tag :p
                                   :content ["hello "]}
                                  "world"]}))))
  (testing "returns string as-is"
    (is (= "text" (r/get-text "text")))))

(deftest test-get-inner-text
  (testing "collapses whitespace"
    (is (= "hello world"
           (r/get-inner-text {:type :element :tag :div
                              :content ["  hello   \n  world  "]}))))
  (testing "trims"
    (is (= "hello"
           (r/get-inner-text {:type :element :tag :div
                              :content ["  hello  "]})))))

(deftest test-get-class-weight
  (testing "positive class adds 25"
    (is (= 25 (r/get-class-weight {:type :element :tag :div
                                   :attrs {:class "article-content"}}))))
  (testing "negative class subtracts 25"
    (is (= -25 (r/get-class-weight {:type :element :tag :div
                                    :attrs {:class "sidebar-ad"}}))))
  (testing "neutral class returns 0"
    (is (= 0 (r/get-class-weight {:type :element :tag :div
                                  :attrs {:class "foo"}}))))
  (testing "positive id adds 25"
    (is (= 25 (r/get-class-weight {:type :element :tag :div
                                   :attrs {:id "main-content"}})))))

(deftest test-count-commas
  (testing "counts commas"
    (is (= 3 (r/count-commas "one, two, three, four"))))
  (testing "no commas"
    (is (= 0 (r/count-commas "no commas here")))))

(deftest test-link-density
  (testing "no links returns 0"
    (is (= 0.0 (r/link-density {:type :element :tag :div
                                :content ["some text"]}))))
  (testing "all links returns 1"
    (is (= 1.0 (r/link-density {:type :element :tag :div
                                :content [{:type :element :tag :a
                                           :attrs {:href "http://x.com"}
                                           :content ["click"]}]}))))
  (testing "partial links"
    (let [ld (r/link-density {:type :element :tag :div
                              :content ["some text "
                                        {:type :element :tag :a
                                         :attrs {:href "http://x.com"}
                                         :content ["link"]}]})]
      (is (and (> ld 0.0) (< ld 1.0))))))

(deftest test-score-element-paragraph
  (testing "short text returns nil"
    (is (nil? (r/score-element-paragraph {:type :element :tag :p
                                          :content ["hi"]}))))
  (testing "longer text returns positive score"
    (let [score (r/score-element-paragraph
                 {:type :element :tag :p
                  :content ["This is a longer paragraph with some content, and a comma."]})]
      (is (number? score))
      (is (pos? score)))))

(deftest test-initialize-node-score
  (testing "div gets +5"
    (is (= 5 (r/initialize-node-score {:type :element :tag :div}))))
  (testing "h1 gets -5"
    (is (= -5 (r/initialize-node-score {:type :element :tag :h1}))))
  (testing "article class adds 25"
    (is (= 30 (r/initialize-node-score {:type :element :tag :div
                                        :attrs {:class "article"}})))))

(deftest test-strip-tags
  (testing "removes script elements"
    (let [tree (html->tree "<html><head><script>alert(1)</script></head><body><p>hi</p></body></html>")
          stripped (r/strip-tags tree)]
      (is (zero? (count (->> (tree-seq map? :content stripped)
                             (filter #(and (r/element-node? %) (= :script (:tag %))))))))))
  (testing "removes style elements"
    (let [tree (html->tree "<html><head><style>body{color:red}</style></head><body><p>hi</p></body></html>")
          stripped (r/strip-tags tree)]
      (is (zero? (count (->> (tree-seq map? :content stripped)
                             (filter #(and (r/element-node? %) (= :style (:tag %))))))))))
  (testing "keeps normal elements"
    (let [tree (html->tree "<html><body><p>hi</p></body></html>")
          stripped (r/strip-tags tree)]
      (is (pos? (count (->> (tree-seq map? :content stripped)
                            (filter #(and (r/element-node? %) (= :p (:tag %)))))))))))

(deftest test-remove-unlikely
  (testing "removes sidebar elements"
    (let [tree (html->tree "<html><body><div class=\"sidebar\">ads</div><div class=\"content\"><p>article</p></div></body></html>")
          cleaned (r/remove-unlikely tree)]
      (is (zero? (count (->> (tree-seq map? :content cleaned)
                             (filter #(and (r/element-node? %)
                                           (re-find #"sidebar" (str (get-in % [:attrs :class])))))))))))
  (testing "keeps article elements"
    (let [tree (html->tree "<html><body><article class=\"story\"><p>content</p></article></body></html>")
          cleaned (r/remove-unlikely tree)]
      (is (pos? (count (->> (tree-seq map? :content cleaned)
                            (filter #(and (r/element-node? %) (= :article (:tag %)))))))))))

(deftest test-score-tree
  (testing "annotates elements with contentScore"
    (let [tree (html->tree "<html><body><p>This is a paragraph with enough text to score above the minimum threshold of twenty-five characters.</p></body></html>")
          scored (r/score-tree tree)]
      (is (every? #(contains? % :readability/contentScore)
                  (->> (tree-seq map? :content scored)
                       (filter r/element-node?))))))
  (testing "scores are non-zero for content"
    (let [tree (html->tree "<html><body><p>This is a paragraph with enough text to score above the minimum threshold of twenty-five characters.</p></body></html>")
          scored (r/score-tree tree)
          scores (->> (tree-seq map? :content scored)
                      (filter r/element-node?)
                      (map #(get % :readability/contentScore 0)))]
      (is (some pos? scores)))))

(deftest test-find-top-candidates
  (testing "returns candidates sorted by adjusted score"
    (let [tree (html->tree "<html><body><p>This is a paragraph with enough text to score above the minimum threshold of twenty-five characters.</p></body></html>")
          cleaned (-> tree r/strip-tags r/remove-unlikely)
          candidates (r/find-top-candidates cleaned 3)]
      (is (<= (count candidates) 3))
      (is (every? #(contains? % :adjusted-score) candidates))
      (when (>= (count candidates) 2)
        (is (>= (:adjusted-score (first candidates))
                (:adjusted-score (second candidates))))))))

(deftest test-extract-metadata
  (testing "extracts title from title tag"
    (let [tree (html->tree "<html><head><title>My Page</title></head><body></body></html>")]
      (is (= "My Page" (:title (r/extract-metadata tree))))))
  (testing "extracts description from meta tag"
    (let [tree (html->tree "<html><head><meta name=\"description\" content=\"Page description\"></head><body></body></html>")]
      (is (= "Page description" (:excerpt (r/extract-metadata tree)))))))

(deftest test-hickory-to-markdown
  (testing "converts headings"
    (is (= "# Hello"
           (-> {:type :element :tag :h1 :content ["Hello"]}
               r/hickory-to-markdown))))
  (testing "converts paragraphs"
    (is (= "Hello world"
           (-> {:type :element :tag :p :content ["Hello world"]}
               r/hickory-to-markdown))))
  (testing "converts links"
    (is (= "[click](http://example.com)"
           (-> {:type :element :tag :a
                :attrs {:href "http://example.com"}
                :content ["click"]}
               r/hickory-to-markdown))))
  (testing "converts images"
    (is (= "![alt](http://img.png)"
           (-> {:type :element :tag :img
                :attrs {:src "http://img.png" :alt "alt"}}
               r/hickory-to-markdown))))
  (testing "converts bold"
    (is (= "**bold**"
           (-> {:type :element :tag :strong :content ["bold"]}
               r/hickory-to-markdown))))
  (testing "converts italic"
    (is (= "*italic*"
           (-> {:type :element :tag :em :content ["italic"]}
               r/hickory-to-markdown))))
  (testing "converts unordered lists"
    (let [md (-> {:type :element :tag :ul
                  :content [{:type :element :tag :li :content ["one"]}
                            {:type :element :tag :li :content ["two"]}]}
                 r/hickory-to-markdown)]
      (is (str/includes? md "- one"))
      (is (str/includes? md "- two"))))
  (testing "converts blockquotes"
    (let [md (-> {:type :element :tag :blockquote
                  :content [{:type :element :tag :p :content ["quoted"]}]}
                 r/hickory-to-markdown)]
      (is (str/includes? md "> quoted"))))
  (testing "converts code blocks"
    (let [md (-> {:type :element :tag :pre
                  :content ["(defn foo [])"]}
                 r/hickory-to-markdown)]
      (is (str/includes? md "```"))
      (is (str/includes? md "(defn foo [])"))))
  (testing "skips script and style"
    (is (= ""
           (-> {:type :element :tag :script :content ["alert(1)"]}
               r/hickory-to-markdown)))))

(defn run-unit-tests []
  (clojure.test/run-tests 'skim.core-test))
