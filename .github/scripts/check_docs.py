#!/usr/bin/env python3
"""Checks the repository's Markdown: relative links, heading anchors and Mermaid blocks.

- Every relative link or image (Markdown or HTML) must point at a file that exists.
- Every `#anchor`, in the same file or another Markdown file, must match a heading,
  using GitHub's rules for turning headings into anchors.
- With --extract-to DIR, every ```mermaid block is written to DIR as its own .mmd file,
  so CI can render each one with mermaid-cli and fail on a syntax error.

Standard library only, so it runs anywhere Python 3.8+ does.
"""
import argparse
import os
import re
import subprocess
import sys

FENCE = re.compile(r"^(```|~~~)")
HEADING = re.compile(r"^(#{1,6})\s+(.*?)\s*#*\s*$")
MD_LINK = re.compile(r"!?\[(?:[^\]\\]|\\.)*\]\(\s*<?([^)\s>]+)>?(?:\s+\"[^\"]*\")?\s*\)")
HTML_LINK = re.compile(r"""(?:href|src)\s*=\s*["']([^"']+)["']""", re.IGNORECASE)
INLINE_CODE = re.compile(r"`+[^`]*`+")
SKIP_DIRS = {".git", "build", ".gradle", "node_modules", ".idea"}


def markdown_files(root):
    try:
        out = subprocess.run(
            ["git", "ls-files", "*.md", "**/*.md"], cwd=root, check=True,
            capture_output=True, text=True,
        ).stdout.split()
        files = sorted(set(out))
        if files:
            return files
    except (OSError, subprocess.CalledProcessError):
        pass
    found = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        for name in filenames:
            if name.lower().endswith(".md"):
                found.append(os.path.relpath(os.path.join(dirpath, name), root))
    return sorted(found)


def slugify(text):
    """GitHub's heading anchor: plain text, lower case, punctuation dropped, spaces to '-'."""
    text = re.sub(r"!?\[([^\]]*)\]\([^)]*\)", r"\1", text)  # links -> their text
    text = re.sub(r"<[^>]+>", "", text)                      # inline HTML
    text = text.replace("`", "").replace("*", "").replace("~", "")
    text = re.sub(r"(?<!\w)_|_(?!\w)", "", text)               # _emphasis_, not snake_case
    text = text.strip().lower()
    text = "".join(ch for ch in text if ch.isalnum() or ch in " -_")
    return text.replace(" ", "-")


def parse(path):
    """Returns (anchors, links, mermaid_blocks) for one Markdown file."""
    anchors, links, blocks = set(), [], []
    counts = {}
    fence, fence_lang, block = None, "", []
    with open(path, encoding="utf-8") as handle:
        lines = handle.read().replace("\r\n", "\n").split("\n")
    for number, line in enumerate(lines, 1):
        stripped = line.strip()
        match = FENCE.match(stripped)
        if fence is None and match:
            fence, fence_lang, block = match.group(1), stripped[3:].strip().lower(), []
            continue
        if fence is not None:
            if stripped.startswith(fence) and stripped.strip("`~") == "":
                if fence_lang == "mermaid":
                    blocks.append(("\n".join(block) + "\n", number - len(block) - 1))
                fence = None
            else:
                block.append(line)
            continue
        heading = HEADING.match(line)
        if heading:
            slug = slugify(heading.group(2))
            seen = counts.get(slug, 0)
            counts[slug] = seen + 1
            anchors.add(slug if seen == 0 else f"{slug}-{seen}")
        text = INLINE_CODE.sub("", line)
        for pattern in (MD_LINK, HTML_LINK):
            for target in pattern.findall(text):
                links.append((number, target))
    return anchors, links, blocks


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", default=".", help="repository root (default: .)")
    parser.add_argument("--extract-to", help="write each mermaid block to this directory")
    args = parser.parse_args()
    root = os.path.abspath(args.root)

    files = markdown_files(root)
    parsed = {f: parse(os.path.join(root, f)) for f in files}
    problems, diagrams = [], 0

    if args.extract_to:
        os.makedirs(args.extract_to, exist_ok=True)

    for rel, (_, links, blocks) in parsed.items():
        base = os.path.dirname(rel)
        for number, target in links:
            if re.match(r"^[a-z][a-z0-9+.-]*:", target, re.IGNORECASE) or target.startswith("//"):
                continue  # http:, https:, mailto: and so on are not checked offline
            path_part, _, anchor = target.partition("#")
            if path_part:
                resolved = os.path.normpath(os.path.join(base, path_part))
                if resolved.startswith(".."):
                    problems.append(f"{rel}:{number}: link leaves the repository: {target}")
                    continue
                if not os.path.exists(os.path.join(root, resolved)):
                    problems.append(f"{rel}:{number}: missing file: {target}")
                    continue
            else:
                resolved = rel
            if anchor and resolved.lower().endswith(".md"):
                known = parsed.get(resolved.replace(os.sep, "/"), (set(), [], []))[0]
                if anchor.lower() not in known:
                    problems.append(f"{rel}:{number}: no heading for anchor: {target}")

        for index, (source, line) in enumerate(blocks, 1):
            diagrams += 1
            if args.extract_to:
                name = re.sub(r"[^A-Za-z0-9]+", "_", rel).strip("_") + f"_{index}_line{line}.mmd"
                with open(os.path.join(args.extract_to, name), "w", encoding="utf-8") as out:
                    out.write(source)

    print(f"Checked {len(files)} Markdown files, "
          f"{sum(len(p[1]) for p in parsed.values())} links, {diagrams} Mermaid diagrams.")
    if problems:
        print(f"\n{len(problems)} problem(s):")
        for problem in problems:
            print(f"  {problem}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
