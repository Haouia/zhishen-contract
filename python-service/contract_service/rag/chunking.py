"""文本切分（阶段③ T3.1 / M2-1）。

- 法规按条文号（"第X条"）切分，条文号前的总则/标题归入 SECTION；
- 通用文本按段落（空行）切分；
- 商业手册按行切分为 HANDBOOK_ITEM；
- 超长段落/条文按 token 滑窗切分（默认 384/64），优先注入 bge tokenizer；
  缺 tokenizer 时使用中文 1 字 1 token 近似并标注 ``char_approx``。

块 ID、字符偏移、条文号、位置（seq）均保持稳定，可回溯到原文。
"""
from __future__ import annotations

import logging
import re
from dataclasses import dataclass

logger = logging.getLogger("contract_service.rag")

_ARTICLE_RE = re.compile(r"第[一二三四五六七八九十百千万零〇两\d]+条")

# 法规条文号（可能跨多行，如"第\n三条"），仅匹配同一行内的常见写法。
_ARTICLE_LINE_RE = re.compile(r"^(第[一二三四五六七八九十百千万零〇两\d]+条)")

# 长段切分参数（M2-1）：超长段落/条文按 384 token 滑窗、64 token 重叠切分。
MAX_TOKENS = 384
OVERLAP_TOKENS = 64
BGE_MODEL = "BAAI/bge-small-zh-v1.5"

# bge tokenizer 懒加载：rag 可选组未安装（sentence-transformers/transformers）时回退字符近似。
_bge_tokenizer = None
_bge_attempted = False


@dataclass(frozen=True)
class Chunk:
    chunk_id: str
    text: str
    char_start: int
    char_end: int
    chunk_type: str  # ARTICLE | SECTION | PARAGRAPH | HANDBOOK_ITEM
    article_no: str | None = None
    locator: dict | None = None
    token_count: int | None = None


def _default_tokenize(text: str) -> list[str]:
    """默认按字符切分（中文 1 字 1 token 近似）；可注入 bge tokenizer 覆盖。"""
    return list(text)


def _get_bge_tokenizer():
    """惰性加载 bge tokenizer；不可用（缺依赖/首次下载失败）返回 None。"""
    global _bge_tokenizer, _bge_attempted
    if not _bge_attempted:
        _bge_attempted = True
        try:
            from transformers import AutoTokenizer
            _bge_tokenizer = AutoTokenizer.from_pretrained(BGE_MODEL)
        except Exception as exc:
            logger.info("bge tokenizer 不可用，改用中文 1 字 1 token 近似：%s", exc)
            _bge_tokenizer = None
    return _bge_tokenizer


def tokenizer_mode() -> str:
    """当前切分 tokenizer 模式：``bge``（真实）或 ``char_approx``（字符近似，须标注）。"""
    return "bge" if _get_bge_tokenizer() is not None else "char_approx"


def tokenize(text: str) -> list[str]:
    """当前 tokenizer 切分（bge 或字符近似）。"""
    tok = _get_bge_tokenizer()
    if tok is not None:
        return tok.tokenize(text)
    return _default_tokenize(text)


def _active_tokenize():
    """返回注入到 ``chunk_long`` 的 tokenizer（bge 不可用时为 None → 字符近似）。"""
    tok = _get_bge_tokenizer()
    return tok.tokenize if tok is not None else None


def chunk_regulation(content: str) -> list[Chunk]:
    """法规文本按条文切分；条文号前内容归入首块 SECTION；超长条文滑窗切分。"""
    matches = list(_ARTICLE_RE.finditer(content))
    if not matches:
        return chunk_paragraphs(content, "SECTION")

    chunks: list[Chunk] = []
    head = content[: matches[0].start()].strip()
    if head:
        chunks.extend(chunk_long(head, base_id="c0000", chunk_type="SECTION", char_offset=0,
                                 tokenize=_active_tokenize()))

    for i, m in enumerate(matches):
        start = m.start()
        end = matches[i + 1].start() if i + 1 < len(matches) else len(content)
        text = content[start:end].strip()
        if text:
            chunks.extend(chunk_long(text, base_id=f"c{i + 1:04d}", chunk_type="ARTICLE",
                                     article_no=m.group(0), char_offset=start,
                                     tokenize=_active_tokenize()))
    return chunks


def chunk_paragraphs(content: str, chunk_type: str = "PARAGRAPH") -> list[Chunk]:
    """按空行/换行切分为段落块；超长段落滑窗切分。"""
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
        offset = start + len(text)
        chunks.extend(chunk_long(text, base_id=f"p{i + 1:04d}", chunk_type=chunk_type,
                                 char_offset=start, tokenize=_active_tokenize()))
    return chunks


def chunk_long(text: str, max_tokens: int = MAX_TOKENS, overlap_tokens: int = OVERLAP_TOKENS,
               tokenize=None, base_id: str = "p", chunk_type: str = "PARAGRAPH",
               article_no: str | None = None, char_offset: int = 0) -> list[Chunk]:
    """超长段落按 token 滑窗切分（chunk_type 默认 PARAGRAPH）。

    - 长度不超过 max_tokens 时返回单块（ID 为 ``base_id``）；
    - 超长时切成多块，ID 依次为 ``base_id``、``base_id-2``、``base_id-3`` …，
      相邻块重叠 ``overlap_tokens`` 个 token；
    - ``char_offset`` 为段落在原文中的起始偏移，用于把子块偏移还原为绝对偏移；
    - ``tokenize`` 为空时使用字符近似（1 字 1 token），否则按给定 tokenizer 保守切分。
    """
    if not text:
        return []
    tokenize = tokenize or _default_tokenize
    tokens = tokenize(text)
    n = len(tokens)
    if n <= max_tokens:
        return [Chunk(base_id, text, char_offset, char_offset + len(text), chunk_type,
                      article_no=article_no, token_count=n)]

    if overlap_tokens >= max_tokens:
        raise ValueError("overlap_tokens 必须小于 max_tokens")

    step = max_tokens - overlap_tokens
    is_char = tokenize is _default_tokenize
    chunks: list[Chunk] = []
    start = 0
    idx = 0
    while start < n:
        window = tokens[start:start + max_tokens]
        if not window:
            break
        if is_char:
            char_start = start
            chunk_text = "".join(window)
        else:
            # 非逐字 tokenizer 的保守回退：按字符比例近似定位窗口
            char_start = _char_start(text, start, tokens)
            chunk_text = _join_window(text, start, window, tokens)
        chunk_id = base_id if idx == 0 else f"{base_id}-{idx + 1}"
        chunks.append(Chunk(chunk_id, chunk_text, char_offset + char_start,
                            char_offset + char_start + len(chunk_text), chunk_type,
                            article_no=article_no, token_count=len(window)))
        idx += 1
        if start + max_tokens >= n:
            break
        start += step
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
    """商业手册/指南按小节标题或段落切分（HANDBOOK_ITEM），超长条目滑窗切分。"""
    lines = [ln.strip() for ln in content.splitlines() if ln.strip()]
    chunks: list[Chunk] = []
    pos = 0
    for i, ln in enumerate(lines):
        # 逐行定位原文偏移（strip 后按首次出现回查），保证可回溯
        start = content.find(ln, pos)
        if start < 0:
            start = pos
        chunks.extend(chunk_long(ln, base_id=f"h{i + 1:04d}", chunk_type="HANDBOOK_ITEM",
                                 char_offset=start, tokenize=_active_tokenize()))
        pos = start + len(ln)
    return chunks
