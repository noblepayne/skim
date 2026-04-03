(ns skim.main
  "CLI entry point and library functions for HTML to markdown conversion.

   As a library:
     (require '[skim.core :as r])
     (r/html->markdown html-string)
     (r/url->markdown \"https://example.com\")

   As a CLI:
     echo \"https://example.com\" | bb -cp /path/to/hickory_bundle hickory_bundle/main.clj
     bb -cp /path/to/hickory_bundle hickory_bundle/main.clj --score https://example.com"
  (:require [hickory-bundle :as h]
            [skim.core :as r]
            [clojure.string :as str]
            [clojure.pprint :as pprint]
            [babashka.http-client :as http]))

(defn usage []
  (println "Usage: bb hickory_bundle/main.clj [options] [url]")
  (println)
  (println "Reads a URL from args or stdin, fetches HTML, converts to markdown.")
  (println)
  (println "Options:")
  (println "  --debug        Print readability scores and candidate info")
  (println "  --metadata     Print metadata as EDN before markdown")
  (println "  --content      Print extracted content as EDN (hickory tree)")
  (println "  --score        Print top candidate scores")
  (println "  --help         Show this help"))

(defn parse-args [args]
  (loop [args args
         opts {:mode :markdown}]
    (if (empty? args)
      opts
      (let [arg (first args)]
        (cond
          (= arg "--debug")
          (recur (rest args) (assoc opts :debug true))
          (= arg "--metadata")
          (recur (rest args) (assoc opts :metadata true))
          (= arg "--content")
          (recur (rest args) (assoc opts :content true))
          (= arg "--score")
          (recur (rest args) (assoc opts :score true))
          (= arg "--help")
          (recur (rest args) (assoc opts :help true))
          :else
          (recur (rest args) opts))))))

(defn run [args]
  (let [opts (parse-args args)
        positional (filterv #(not (.startsWith % "--")) args)]
    (when (:help opts)
      (usage)
      (System/exit 0))

    (let [url (or (first positional)
                  (when-let [input (try (slurp *in*) (catch Exception _ nil))]
                    (str/trim input)))
          html (if (and url (str/starts-with? url "http"))
                 (let [resp (http/get url {:throw false
                                           :timeout 10000})]
                   (if (<= 200 (:status resp) 299)
                     (:body resp)
                     (throw (ex-info (str "HTTP " (:status resp) " fetching " url)
                                     {:status (:status resp)
                                      :url url}))))
                 (or url ""))
          tree (-> html h/parse h/as-hickory)
          cleaned (-> tree r/strip-tags r/remove-unlikely)
          content (r/extract-content cleaned)
          metadata (r/extract-metadata tree)
          markdown (r/hickory-to-markdown content)]

      (when (:debug opts)
        (println "=== Readability Debug ===")
        (println "Title:" (:title metadata))
        (println "Byline:" (:byline metadata))
        (println "Excerpt:" (:excerpt metadata))
        (println "Site:" (:site-name metadata))
        (println))

      (when (:score opts)
        (println "=== Top Candidates ===")
        (doseq [{:keys [score adjusted-score link-density node]}
                (r/find-top-candidates cleaned 5)]
          (let [text (r/get-inner-text node)
                preview (subs text 0 (min 100 (count text)))]
            (printf "  Score: %.1f  Adj: %.1f  LD: %.2f  | %s\n"
                    (double score) (double adjusted-score) link-density preview)))
        (println))

      (when (:metadata opts)
        (println ";; Metadata")
        (pprint/pprint metadata)
        (println))

      (when (:content opts)
        (println ";; Content (hickory tree)")
        (pprint/pprint content)
        (println))

      (when (= (:mode opts) :markdown)
        (println markdown)))))

;; Run when executed as a script (not when required as a library via -e)
(when (= *file* (System/getProperty "babashka.file"))
  (run *command-line-args*))
