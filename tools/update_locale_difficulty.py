#!/usr/bin/env python3
import json
import re
import sys
from pathlib import Path
from urllib.request import urlopen

WIKI_URLS = {
    "en": "https://en.wikipedia.org/wiki/English_language",
    "fr": "https://en.wikipedia.org/wiki/French_language",
    "ar": "https://en.wikipedia.org/wiki/Arabic",
    "kab": "https://en.wikipedia.org/wiki/Kabyle_language",
}

WIKI_ARTICLE_URLS = {
    "en": "https://en.wikipedia.org/wiki/English_Wikipedia",
    "fr": "https://en.wikipedia.org/wiki/French_Wikipedia",
    "ar": "https://en.wikipedia.org/wiki/Arabic_Wikipedia",
    "kab": "https://en.wikipedia.org/wiki/Kabyle_Wikipedia",
}


def fetch_text(url: str) -> str:
    with urlopen(url) as resp:
        return resp.read().decode("utf-8", errors="replace")


def extract_number(text: str, patterns: list[str]) -> float | int:
    for pattern in patterns:
        m = re.search(pattern, text, re.IGNORECASE | re.DOTALL)
        if m:
            raw = m.group(1).replace(",", "").replace("\xa0", " ")
            raw = raw.strip()
            if raw.endswith("+"):
                raw = raw[:-1]
            try:
                return int(raw)
            except ValueError:
                try:
                    return float(raw)
                except ValueError:
                    pass
    raise SystemExit(f"could not extract a number using {patterns}")


def main() -> int:
    root = Path(__file__).resolve().parents[1]
    out = root / "app/src/main/assets/locale_difficulty.json"
    data = {
        "source": "Wikipedia",
        "generated_from": list(WIKI_URLS.values()) + list(WIKI_ARTICLE_URLS.values()),
        "generated_at": "",
        "locales": {},
    }
    for tag, url in WIKI_URLS.items():
        page = fetch_text(url)
        speakers = extract_number(page, [
            r"([\d.,]+)\s+million speakers",
            r"([\d.,]+)\s+billion speakers",
            r"([\d.,]+)\s+million",
        ])
        if isinstance(speakers, float) and "billion" in page.lower():
            speakers *= 1000.0
        articles_page = fetch_text(WIKI_ARTICLE_URLS[tag])
        articles = extract_number(articles_page, [
            r"([\d,]+)\+\s*articles",
            r"([\d,]+)\s*articles",
        ])
        data["locales"][tag] = {
            "estimatedSpeakerMillions": float(speakers),
            "digitalCorpusScore": int(articles),
        }
    out.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
