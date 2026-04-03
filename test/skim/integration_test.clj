(ns skim.integration-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [hickory-bundle :as h]
            [skim.core :as r]
            [babashka.http-client :as http]))

;; -- Integration tests against real URLs -------------------------------------

(defn- process-html
  "Process HTML string directly (no fetch)."
  [html]
  (let [tree (-> html h/parse h/as-hickory)
        cleaned (-> tree r/strip-tags r/remove-unlikely)
        content (r/extract-content cleaned)
        metadata (r/extract-metadata tree)
        markdown (r/hickory-to-markdown content)]
    {:metadata metadata
     :content content
     :markdown markdown
     :candidates (r/find-top-candidates cleaned 5)}))

(defn- fetch-and-process
  "Fetch URL and process."
  [url]
  (let [resp (http/get url {:throw false :timeout 10000})
        html (if (<= 200 (:status resp) 299) (:body resp) "")]
    (assoc (process-html html) :url url)))

(deftest test-example-com
  (testing "extracts content from example.com"
    (let [result (fetch-and-process "https://example.com")]
      (is (= "Example Domain" (:title (:metadata result))))
      (is (str/includes? (:markdown result) "Example Domain"))
      (is (str/includes? (:markdown result) "documentation examples"))
      (is (str/includes? (:markdown result) "iana.org")))))

(deftest test-phoronix-article
  (testing "extracts article content from Phoronix"
    (let [result (fetch-and-process "https://www.phoronix.com/news/Microsoft-AI-Agent-Governance")
          md (:markdown result)]
      (is (str/includes? (:title (:metadata result)) "Microsoft"))
      (is (str/includes? (:title (:metadata result)) "AI Agents"))
      (is (str/includes? md "Agent Governance Toolkit"))
      (is (str/includes? md "open-source"))
      (is (str/includes? md "MIT"))
      (is (str/includes? md "github.com"))
      (let [top (first (:candidates result))]
        (is (pos? (:adjusted-score top)))
        (is (< (:link-density top) 0.1))))))

(deftest test-static-html-content
  (testing "extracts content from a realistic static HTML page"
    (let [html (str "<!DOCTYPE html><html><head>"
                    "<title>Test Article</title>"
                    "<meta name=\"description\" content=\"A test article about Clojure.\">"
                    "<style>body{margin:0}</style>"
                    "<script>console.log('hi')</script>"
                    "</head><body>"
                    "<nav class=\"navigation\"><a href=\"/\">Home</a></nav>"
                    "<div class=\"sidebar\">Ad content here</div>"
                    "<article class=\"story-content\">"
                    "<h1>Test Article</h1>"
                    "<p>This is the first paragraph of our test article. It has enough text to score well in the readability algorithm because it contains many words and several commas, which is good.</p>"
                    "<p>Here is another paragraph with <strong>bold text</strong> and <em>italic text</em> and a <a href=\"https://example.com\">link</a>.</p>"
                    "<blockquote><p>A quoted passage from someone important.</p></blockquote>"
                    "<ul><li>First item</li><li>Second item</li><li>Third item</li></ul>"
                    "<pre><code>(defn hello [] (println \"world\"))</code></pre>"
                    "</article>"
                    "<div class=\"comments\"><p>Comments section</p></div>"
                    "<footer class=\"footer\">Footer content</footer>"
                    "</body></html>")
          result (process-html html)]
      (is (= "Test Article" (:title (:metadata result))))
      (is (= "A test article about Clojure." (:excerpt (:metadata result))))
      (let [md (:markdown result)]
        (is (str/includes? md "# Test Article"))
        (is (str/includes? md "**bold text**"))
        (is (str/includes? md "*italic text*"))
        (is (str/includes? md "[link](https://example.com)"))
        (is (str/includes? md "> A quoted passage"))
        (is (str/includes? md "- First item"))
        (is (str/includes? md "```"))
        (is (not (str/includes? md "Ad content")))
        (is (not (str/includes? md "Comments section")))))))

(defn run-integration-tests []
  (clojure.test/run-tests 'skim.integration-test))
