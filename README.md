# skim

Mozilla Readability algorithm + hickory-to-markdown converter for Babashka.

Turns any HTML page into clean markdown by parsing it with jsoup, scoring
content using the Mozilla Readability algorithm, extracting the main article
body, and converting the hickory tree to markdown.

## Quick Start

```bash
cd /home/wes/src/hickory_bundle

# Convert a URL to markdown
bb -cp . skim/main.clj https://example.com

# See scoring debug info
bb -cp . skim/main.clj --score https://www.phoronix.com/news/some-article

# See metadata
bb -cp . skim/main.clj --metadata https://example.com

# Pipe a URL from stdin
echo "https://example.com" | bb -cp . skim/main.clj
```

## As a Library

```clojure
(require '[skim.core :as r])

;; From HTML string
(r/html->markdown "<html><body><article><p>Hello world</p></article></body></html>")
;; => {:title nil, :byline nil, :excerpt "Hello world", :site-name nil,
;;     :content <hickory-node>, :markdown "Hello world"}

;; From URL (fetches with redirects, 10s timeout)
(r/url->markdown "https://example.com")

;; Just fetch HTML
(r/fetch-html "https://example.com")
```

## How It Works

```
HTML ──jsoup──► hickory tree ──strip-tags──► remove-unlikely──► score-tree
                                                                    │
markdown ◄── hickory-to-markdown ◄── find-content-root ◄── extract-content
```

### Pipeline Stages

1. **Parse** — `hickory-bundle/parse` + `as-hickory` via jsoup
2. **Strip** — Remove `<script>`, `<style>`, `<noscript>` elements
3. **Filter** — Remove unlikely candidates (ads, nav, sidebar, comments) by
   regex matching on class/id attributes
4. **Score** — Bottom-up recursive pass annotating each element with:
   - `:readability/contentScore` — accumulated score including children
   - `:readability/elemScore` — this element's own paragraph score
   - Scoring: +1 base, +1 per comma, +1 per 100 chars (max 3), tag bonuses,
     class weight (+25/-25). Only `tags-to-score` elements (p, td, pre,
     section, h2-h6) get paragraph scores, using direct text only.
5. **Rank** — `find-content-root` scores each container by cumulative elemScore
   of its paragraph descendants, prefers article > section > div
6. **Convert** — Recursive hickory-to-markdown: headings, paragraphs, links,
   images, lists, bold, italic, code, blockquotes, pre blocks

## Public API

### `skim.core`

| Function | Description |
|----------|-------------|
| `html->markdown` | Full pipeline: HTML string → `{:title :byline :excerpt :markdown ...}` |
| `url->markdown` | Fetch URL → `html->markdown` |
| `fetch-html` | Fetch URL with redirects, 10s timeout, throws on non-2xx |
| `score-tree` | Annotate hickory tree with readability scores |
| `find-top-candidates` | Return top N candidates sorted by adjusted score |
| `extract-content` | Extract the best content subtree |
| `extract-metadata` | Extract title, byline, excerpt from meta tags |
| `hickory-to-markdown` | Convert hickory subtree to markdown string |
| `strip-tags` | Remove script/style/noscript elements |
| `remove-unlikely` | Remove ad/nav/sidebar/comment elements by class/id regex |
| `get-text` | Recursively extract all text from a node |
| `get-inner-text` | Get normalized text (collapsed whitespace, trimmed) |
| `link-density` | Ratio of link text to total text in a node |

### `skim.main`

| Function | Description |
|----------|-------------|
| `run` | CLI entry point: `(run ["--score" "https://..."])` |

## CLI Options

```
bb -cp . skim/main.clj [options] [url]

Options:
  --debug        Print readability scores and candidate info
  --metadata     Print metadata as EDN before markdown
  --content      Print extracted content as EDN (hickory tree)
  --score        Print top candidate scores
  --help         Show this help
```

URL can be passed as an argument or piped via stdin.

## Development

```bash
cd /home/wes/src/hickory_bundle

# Run all tests
bb test

# Unit tests only
bb test:unit

# Integration tests (hits real URLs)
bb test:integration

# Lint
bb lint

# Format
bb fmt
bb fmt:check
```

## File Structure

```
hickory_bundle.clj               # ns hickory-bundle (core bundle, untouched)
skim/
  core.clj                       # ns skim.core (readability + markdown)
  main.clj                       # ns skim.main (CLI entry point)
test/
  skim/
    core_test.clj                # 14 unit tests, 46 assertions
    integration_test.clj         # 3 integration tests, 23 assertions
bb.edn                           # Babashka tasks
AGENTS.md                        # Developer guide
README.md                        # This file
```

## Design Decisions

**Why babashka.http-client over slurp?**
- Follows redirects automatically
- Configurable timeout (10s default)
- Proper error handling with status codes

**Why bottom-up scoring instead of path-based?**
- The Mozilla algorithm propagates paragraph scores to ancestors (parent gets
  full score, grandparent gets half, etc.)
- Using `zip/path` vectors as map keys fails because the node maps are different
  object instances between collection and annotation passes
- A single recursive bottom-up pass returns `[annotated-node, elem-score]`
  tuples, naturally propagating scores upward without any key-matching issues

**Why find-content-root instead of single-candidate?**
- The top-scoring element is often a narrow leaf (`<p>`, `<li>`) or an
  isolated high-scoring element (author bio) rather than the article container
- Looking at which *container* holds the most cumulative paragraph score
  naturally finds the article body

**Why direct-text-only scoring?**
- Container elements (`<section>`, `<div>`) with no direct text but lots of
  descendant text would get inflated scores
- Only elements with actual direct text content should score as paragraphs

## What's Not Done Yet

- Sibling joining (Mozilla includes adjacent siblings with sufficient content)
- Alternative candidate promotion (common ancestor of similar-scoring candidates)
- Retry with degraded flags (if result < 500 chars, re-run without stripping)
- Data table preservation
- Lazy image fixing (`data-src` → `src`)
- JSON-LD metadata extraction
- Title cleaning (strip site name, separators)
- Relative URL → absolute URL conversion
- Markdown tables, definition lists, footnotes
- JS-rendered sites need headless browser (NYT, CNBC, etc.)

## References

- [mozilla/readability](https://github.com/mozilla/readability) — scoring algorithm,
  regex patterns, candidate selection, link density penalty
- [buriy/python-readability](https://github.com/buriy/python-readability) — Python port,
  algorithm confirmation, metadata extraction
- [JohannesKaufmann/html-to-markdown](https://github.com/JohannesKaufmann/html-to-markdown) —
  tag conversion, markdown escaping, block vs inline handling

## Test Results

```
Unit tests:        14 tests, 46 assertions — 0 failures
Integration tests:  3 tests, 23 assertions — 0 failures
Lint:               0 errors, 2 style warnings (test files only)
Format:             All files formatted correctly
```
