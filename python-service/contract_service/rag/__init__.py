"""本地 RAG 管线（阶段③）。

模块分工：
- ``chunking``  切分（合同按段落、法规按条文、长段滑窗）
- ``embedding`` 嵌入（sentence-transformers 加载 BAAI/bge-small-zh-v1.5）
- ``chroma_store`` Chroma 向量索引（知识库/合同按版本建集合）
- ``bm25``      关键词倒排索引（jieba 分词）
- ``fusion``    向量+BM25 RRF 融合
- ``cache``     Redis 版本化缓存（故障回退直查）
"""
