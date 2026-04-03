# AGENTS.md - skim

> "Simple is the opposite of complex. Easy is the opposite of hard."
> — Rich Hickey

## What This Is

**skim** — Mozilla Readability algorithm ported to Clojure, working on hickory
data structures, converting HTML to clean markdown.

It consumes `hickory-bundle` (the core HTML parsing library in `hickory_bundle.clj`)
as a dependency. It is NOT part of hickory-bundle.

## Architecture

```
hickory_bundle.clj          # ns hickory-bundle — core bundle (jsoup parse, as-hickory, selectors, zippers)
skim/
  core.clj                  # ns skim.core — readability scoring + hickory→markdown
  main.clj                  # ns skim.main — CLI entry point
test/
  skim/
    core_test.clj           # 14 unit tests, 46 assertions
    integration_test.clj    # 3 integration tests against real URLs (hits live web)
```

## The Pipeline

```
HTML ──jsoup──► hickory tree ──strip-tags──► remove-unlikely──► score-tree
                                                                    │
markdown ◄── hickory-to-markdown ◄── find-content-root ◄── extract-content
```

### Stages

1. **Parse** — `hickory-bundle/parse` + `as-hickory` via jsoup
2. **Strip** — Remove `<script>`, `<style>`, `<noscript>`
3. **Filter** — Remove unlikely candidates (ads, nav, sidebar, comments) by
   regex on class/id attributes
4. **Score** — Bottom-up recursive pass:
   - Only elements in `tags-to-score` (p, td, pre, section, h2-h6) get paragraph scores
   - Score = 1 base + 1 per comma + 1 per 100 chars (max 3) + tag bonus + class weight
   - Uses *direct text* only (not recursive) so containers don't get inflated scores
5. **Rank** — `find-content-root` scores each container by cumulative elemScore
   of its paragraph descendants, prefers article > section > div
6. **Convert** — Recursive hickory-to-markdown: headings, paragraphs, links,
   images, lists, bold, italic, code, blockquotes, pre blocks

### Key Design Decisions

**Why bottom-up scoring instead of path-based?**
- Mozilla propagates paragraph scores to ancestors (parent full, grandparent half, etc.)
- Using `zip/path` vectors as map keys fails — node maps are different object instances
- Single recursive bottom-up pass returns `[annotated-node, elem-score]` tuples,
  naturally propagating scores upward

**Why `find-content-root` instead of single-candidate?**
- Top-scoring `<p>` might be an author bio (long, comma-rich)
- Looking at which *container* holds the most cumulative paragraph score
  naturally finds the article body, not isolated high-scoring elements

**Why `babashka.http-client` over `slurp`?**
- Follows redirects automatically
- Configurable timeout (10s default)
- Proper error handling with status codes

**Why direct-text-only scoring?**
- Container elements (`<section>`, `<div>`) with no direct text but lots of
  descendant text would get inflated scores
- Only elements with actual direct text content should score as paragraphs

## Build/Test/Lint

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

## CLI Usage

```bash
# Convert URL to markdown
bb -cp . skim/main.clj https://example.com

# Debug: see scoring
bb -cp . skim/main.clj --score https://www.phoronix.com/news/some-article

# Debug: see metadata
bb -cp . skim/main.clj --metadata https://example.com

# Pipe URL from stdin
echo "https://example.com" | bb -cp . skim/main.clj
```

## Library Usage

```clojure
(require '[skim.core :as r])

;; From HTML string
(r/html->markdown "<html><body><article><p>Hello</p></article></body></html>")
;; => {:title nil, :byline nil, :excerpt "Hello", :markdown "Hello", ...}

;; From URL
(r/url->markdown "https://example.com")

;; Just fetch HTML
(r/fetch-html "https://example.com")
```

## Code Style

- **Babashka** — single file is fine, no need to split into namespaces unless >1000 lines
- **Data over objects** — maps, vectors, keywords. EDN internally, JSON at boundaries
- **Functional core, imperative shell** — pure scoring/conversion functions,
  HTTP fetch at the edge
- **Comments explain WHY not WHAT** — the code shows what
- **cljfmt** for formatting, **clj-kondo** for linting

## When Code Goes Wrong

- **Parenthesis issues** — after 2-3 attempts, rewrite with heredoc:
  ```bash
  cat > file.clj << 'EOF'
  (ns ...)
  EOF
  ```
- **Namespace loading errors** — check `bb -cp . -e "(require 'skim.core)"` to isolate
- **Use `clojure-dev_clojure_edit`** for Clojure files, not generic text replacement

## References / Inspirations

- [mozilla/readability](https://github.com/mozilla/readability) — the scoring algorithm,
  regex patterns (unlikely-candidates, positive/negative), candidate selection,
  link density penalty, ancestor score propagation
- [buriy/python-readability](https://github.com/buriy/python-readability) — Python port,
  confirmed the algorithm approach, metadata extraction patterns
- [JohannesKaufmann/html-to-markdown](https://github.com/JohannesKaufmann/html-to-markdown) —
  tag conversion patterns, markdown escaping rules, block vs inline element handling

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

## Test Results

```
Unit tests:        14 tests, 46 assertions — 0 failures
Integration tests:  3 tests, 23 assertions — 0 failures
Lint:               0 errors, 2 style warnings (test files only)
Format:             All files formatted correctly
```
