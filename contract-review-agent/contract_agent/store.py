import json
import sqlite3
import uuid
from contextlib import contextmanager
from pathlib import Path

from .schema import Document, canonical, digest, validate_review


class Store:
    def __init__(self, folder: str | Path):
        self.folder = Path(folder)
        self.folder.mkdir(parents=True, exist_ok=True)
        self.path = self.folder / "workspace.sqlite"
        with self.connect() as c:
            c.executescript("""
                CREATE TABLE IF NOT EXISTS documents(id TEXT PRIMARY KEY, parsed TEXT NOT NULL,
                    original BLOB NOT NULL, head_sha TEXT NOT NULL, head_version INTEGER NOT NULL);
                CREATE TABLE IF NOT EXISTS runs(id TEXT PRIMARY KEY, document_id TEXT NOT NULL,
                    party TEXT NOT NULL, mode TEXT NOT NULL, status TEXT NOT NULL, report TEXT,
                    error TEXT, decisions TEXT, result_version INTEGER, created_at TEXT DEFAULT CURRENT_TIMESTAMP);
                CREATE TABLE IF NOT EXISTS versions(document_id TEXT, number INTEGER, content TEXT NOT NULL,
                    sha TEXT NOT NULL, run_id TEXT UNIQUE, PRIMARY KEY(document_id,number));
                CREATE TABLE IF NOT EXISTS calls(run_id TEXT, step INTEGER, state TEXT NOT NULL,
                    response TEXT, reserve_micro INTEGER NOT NULL, usage TEXT, elapsed REAL,
                    PRIMARY KEY(run_id,step));
                CREATE TABLE IF NOT EXISTS events(id INTEGER PRIMARY KEY, run_id TEXT,
                    kind TEXT, details TEXT, created_at TEXT DEFAULT CURRENT_TIMESTAMP);
            """)

    @contextmanager
    def connect(self):
        c = sqlite3.connect(self.path, timeout=20)
        c.row_factory = sqlite3.Row
        try:
            c.execute("BEGIN IMMEDIATE")
            yield c
            c.commit()
        except BaseException:
            c.rollback()
            raise
        finally:
            c.close()

    def create(self, doc: Document, original: bytes, party: str, mode: str) -> str:
        if not party.strip() or party.strip() not in doc.text():
            raise ValueError("请确认原文中出现的我方主体名称")
        if mode not in {"offline", "live", "baseline"}:
            raise ValueError("运行模式无效")
        did, rid = str(uuid.uuid4()), str(uuid.uuid4())
        with self.connect() as c:
            c.execute("INSERT INTO documents VALUES(?,?,?,?,1)", (did, doc.model_dump_json(), original, doc.sha256))
            c.execute("INSERT INTO versions VALUES(?,1,?,?,NULL)", (did, doc.text(), doc.sha256))
            c.execute("INSERT INTO runs(id,document_id,party,mode,status) VALUES(?,?,?,?,?)",
                      (rid, did, party.strip(), mode, "READY"))
        return rid

    def run(self, rid):
        with self.connect() as c:
            row = c.execute("SELECT r.*,d.parsed,d.head_sha FROM runs r JOIN documents d ON d.id=r.document_id WHERE r.id=?", (rid,)).fetchone()
            if not row:
                raise ValueError("任务不存在")
            return dict(row)

    def history(self):
        with self.connect() as c:
            return [dict(r) for r in c.execute("SELECT id,party,mode,status,created_at FROM runs ORDER BY rowid DESC LIMIT 100")]

    def update(self, rid, status, report=None, error=None):
        with self.connect() as c:
            c.execute("UPDATE runs SET status=?,report=COALESCE(?,report),error=? WHERE id=?",
                      (status, canonical(report) if report is not None else None, error, rid))

    def event(self, rid, kind, details):
        with self.connect() as c:
            c.execute("INSERT INTO events(run_id,kind,details) VALUES(?,?,?)", (rid, kind, canonical(details)))

    def events(self, rid):
        with self.connect() as c:
            return [dict(r) | {"details": json.loads(r["details"])} for r in c.execute(
                "SELECT * FROM events WHERE run_id=? ORDER BY id", (rid,))]

    def claim(self, rid, step, reserve=0, budget=0):
        with self.connect() as c:
            row = c.execute("SELECT * FROM calls WHERE run_id=? AND step=?", (rid, step)).fetchone()
            if row:
                if row["state"] == "DONE":
                    return json.loads(row["response"])
                raise RuntimeError("模型发送状态不明；禁止自动重发，请先核对供应商记录")
            total = c.execute("SELECT COALESCE(SUM(reserve_micro),0) FROM calls").fetchone()[0]
            if reserve and (budget <= 0 or total + reserve > budget):
                raise ValueError("本机累计模型预算不足，本次未发送")
            c.execute("INSERT INTO calls(run_id,step,state,reserve_micro) VALUES(?,?,'SENDING',?)", (rid, step, reserve))
        return None

    def finish_call(self, rid, step, response, elapsed):
        with self.connect() as c:
            c.execute("UPDATE calls SET state='DONE',response=?,usage=?,elapsed=? WHERE run_id=? AND step=?",
                      (canonical(response), canonical(response.get("usage", {})), elapsed, rid, step))

    def uncertain_call(self, rid, step):
        with self.connect() as c:
            c.execute("UPDATE calls SET state='UNCERTAIN' WHERE run_id=? AND step=?", (rid, step))

    def calls(self, rid):
        with self.connect() as c:
            return [dict(r) for r in c.execute("SELECT step,state,reserve_micro,usage,elapsed FROM calls WHERE run_id=? ORDER BY step", (rid,))]

    def approve(self, rid: str, accepted: list[str]):
        if not isinstance(accepted, list) or any(not isinstance(v, str) for v in accepted) or len(set(accepted)) != len(accepted):
            raise ValueError("确认候选 ID 必须为无重复列表")
        decisions = canonical(sorted(accepted))
        with self.connect() as c:
            r = c.execute("SELECT * FROM runs WHERE id=?", (rid,)).fetchone()
            if r is None:
                raise ValueError("任务不存在")
            if r["decisions"] is not None:
                if decisions != r["decisions"]:
                    raise ValueError("任务已确认，不能改变已完成选择")
                return r["result_version"]
            if r["status"] != "AWAITING_APPROVAL":
                raise ValueError("任务尚未进入人工确认")
            d = c.execute("SELECT * FROM documents WHERE id=?", (r["document_id"],)).fetchone()
            doc = Document.model_validate_json(d["parsed"])
            if d["head_sha"] != doc.sha256:
                raise ValueError("原文版本已变化，旧候选失效")
            report = validate_review(json.loads(r["report"]), doc, {b.id for b in doc.blocks})
            candidates = {v.id: v for v in report.revisions}
            if not set(accepted) <= candidates.keys():
                raise ValueError("候选 ID 不存在")
            selected = [v for v in report.revisions if v.id in accepted]
            if len({v.block_id for v in selected}) != len(selected):
                raise ValueError("修改目标重叠，请分别选择或重新生成建议")
            changes = {v.block_id: v for v in selected}
            lines = []
            for b in doc.blocks:
                change = changes.get(b.id)
                # 与 python-service / Java ConflictResolver 同序：先插入前文，再替换或保留原块，最后插入后文
                if change and change.operation == "insert_before":
                    lines.append(change.replacement)
                lines.append(change.replacement if change and change.operation == "replace" else b.text)
                if change and change.operation == "insert_after":
                    lines.append(change.replacement)
            content = "\n".join(lines)
            if len(content) > 40000:
                raise ValueError("修订正文超过导出限制")
            number = d["head_version"]
            if selected:
                number += 1
                c.execute("INSERT INTO versions VALUES(?,?,?,?,?)", (d["id"], number, content, digest(content), rid))
                c.execute("UPDATE documents SET head_sha=?,head_version=? WHERE id=?", (digest(content), number, d["id"]))
            c.execute("UPDATE runs SET decisions=?,result_version=?,status='DONE' WHERE id=?", (decisions, number, rid))
            c.execute("INSERT INTO events(run_id,kind,details) VALUES(?,'human_confirmation',?)", (rid, canonical({
                "accepted": sorted(accepted), "rejected": sorted(candidates.keys() - set(accepted)), "version": number})))
            return number

    def version(self, rid):
        run = self.run(rid)
        if run["status"] != "DONE":
            raise ValueError("请先确认修改")
        with self.connect() as c:
            return dict(c.execute("SELECT * FROM versions WHERE document_id=? AND number=?",
                                 (run["document_id"], run["result_version"])).fetchone())
