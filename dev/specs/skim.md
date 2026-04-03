# skim — Readability + Markdown Pipeline

## What Exists
- `hickory_bundle.clj` — Core lib: parse, as-hickory, selectors, zippers
- `skim/core.clj` — Mozilla Readability port + hickory-to-markdown
- `skim/main.clj` — CLI entry point + library functions
- `test/skim/core_test.clj` — 14 unit tests, 46 assertions
- `test/skim/integration_test.clj` — 3 integration tests against real URLs

## What Works
- HTTP fetching via `babashka.http-client` with redirects, 10s timeout
- `strip-tags` — removes script, style, noscript
- `remove-unlikely` — strips ad/nav/sidebar/comment by regex on class/id
- `score-tree` — bottom-up recursive pass, direct-text-only scoring
- `find-content-root` — container with highest cumulative paragraph score
- `extract-content` — returns the best content subtree
- `extract-metadata` — pulls title, byline, excerpt from meta tags
- `hickory-to-markdown` — headings, links, images, lists, bold, italic, code, blockquotes, pre
- CLI: `bb -cp . skim/main.clj [--score|--metadata|--debug] <url>`
- Library: `(require '[skim.core :as r])` then `(r/html->markdown html)`

## Verified
- 17 tests passing (14 unit + 3 integration), 69 assertions
- clj-kondo: 0 errors
- cljfmt: all files formatted correctly
- Works on: Phoronix, Seattle Times, example.com
- Does NOT work on JS-rendered sites (NYT, CNBC) — need headless browser

## What's Missing (Future)
- Sibling joining
- Alternative candidate promotion
- Retry with degraded flags
- Data table preservation
- Lazy image fixing
- JSON-LD metadata extraction
- Title cleaning
- Relative URL → absolute URL conversion
- Markdown tables, definition lists, footnotes
