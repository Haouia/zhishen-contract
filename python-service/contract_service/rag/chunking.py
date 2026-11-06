"""文本切分（阶段③ T3.1）。

- 法规按条文号（"第X条"）切分，条文号前的总则/标题归入 SECTION；
- 通用文本按段落（空行）切分；
- 超长段落按 token 滑窗切分（默认中文按字近似 1 字 = 1 token，可注入 bge tokenizer）。
"""
from __future__ import annotations

import re
from dataclasses import dataclass

_ARTICLE_RE = re.compile(r"第[一二三四五六七八九十百千万零〇两\d]+条")

# 法规条文号（可能跨多行，如"第\n三条"），仅匹配同一行内的常见写法。
_ARTICLE_LINE_RE = re.compile(r"^(第[一二三四五六七八九十百千万零〇两\d]+条)")


@dataclass(frozen=True)
class Chunk:
    chunk_id: str
    text: str
    char_start: int
    char_end: int
    chunk_type: str  # ARTICLE | SECTION | PARAGRAPH | HANDBOOK_ITEM
    article_no: str | None = None
    locator: dict | None = None


def _default_tokenize(text: str) -> list[str]:
    """默认按字符切分（中文 1 字 1 token 近似）；可注入 bge tokenizer 覆盖。"""
    return list(text)


def chunk_regulation(content: str) -> list[Chunk]:
    """法规文本按条文切分；条文号前内容归入首块 SECTION。"""
    matches = list(_ARTICLE_RE.finditer(content))
    chunks: list[Chunk] = []
    if not matches:
        return chunk_paragraphs(content, "SECTION")

    head = content[: matches[0].start()].strip()
    if head:
        chunks.append(Chunk("c0000", head, 0, matches[0].start(), "SECTION"))

    for i, m in enumerate(matches):
        start = m.start()
        end = matches[i + 1].start() if i + 1 < len(matches) else len(content)
        text = content[start:end].strip()
        if text:
            chunks.append(Chunk(f"c{i + 1:04d}", text, start, end, "ARTICLE", article_no=m.group(0)))
    return chunks


def chunk_paragraphs(content: str, chunk_type: str = "PARAGRAPH") -> list[Chunk]:
    """按空行/换行切分为段落块。"""
    parts = re.split(r"\n\s*\n", content)
    chunks: list[Chunk] = []
    offset = 0
    for i, part in enumerate(parts):
        text = part.strip()
        if not text:
            offset += len(part) + (1 if offset else 0)
            continue
        # 定位该段在原文中的起始偏移
        start = content.index(text, offset)
        end = start + len(text)
        offset = end
        chunks.append(Chunk(f"p{i + 1:04d}", text, start, end, chunk_type))
    return chunks


def chunk_long(text: str, max_tokens: int = 384, overlap_tokens: int = 64,
               tokenize=None) -> list[Chunk]:
    """超长段落按 token 滑窗切分（chunk_type 保持 PARAGRAPH）。"""
    tokenize = tokenize or _default_tokenize
    tokens = tokenize(text)
    if len(tokens) <= max_tokens:
        return [Chunk("p0001", text, 0, len(text), "PARAGRAPH")]

    step = max_tokens - overlap_tokens
    chunks: list[Chunk] = []
    idx = 0
    for start in range(0, len(tokens), step):
        window = tokens[start:start + max_tokens]
        if not window:
            break
        # 将 token 窗口还原为原文子串（按字符 tokenizer 时等价于切片）
        char_start = len("".join(tokens[:start])) if tokenize is _default_tokenize else _char_start(text, start, tokens)
        chunk_text = "".join(window) if tokenize is _default_tokenize else _join_window(text, start, window, tokens)
        chunks.append(Chunk(f"p{idx + 1:04d}", chunk_text, char_start, char_start + len(chunk_text), "PARAGRAPH"))
        idx += 1
        if start + max_tokens >= len(tokens):
            break
    return chunks


def _char_start(text: str, token_index: int, tokens: list[str]) -> int:
    # 非逐字 tokenizer 的保守回退：按比例近似
    return min(len(text), int(len(text) * token_index / max(1, len(tokens))))


def _join_window(text: str, start: int, window: list[str], tokens: list[str]) -> str:
    # 非逐字 tokenizer 的保守回退：直接按字符比例截取
    begin = _char_start(text, start, tokens)
    end = _char_start(text, start + len(window), tokens)
    return text[begin:end]


def split_handbook(content: str) -> list[Chunk]:
    """商业手册/指南按小节标题或段落切分（HANDBOOK_ITEM）。"""
    # 按换行切分，保留每行作为条目；空行合并
    lines = [ln.strip() for ln in content.splitlines() if ln.strip()]
    return [Chunk(f"h{i + 1:04d}", ln, i, i + 1, "HANDBOOK_ITEM") for i, ln in enumerate(lines)]
