"""Create a source-only delivery with an explicit allowlist; never include local credentials."""
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED
import hashlib

root = Path(__file__).resolve().parents[1]
out = root.parent / '智审合同-V6.0-Java-AI助手首版候选源码与文档-v1.zip'
if out.exists():
    raise FileExistsError(f'Preserving existing archive: {out.name}')
files = [root / p for p in ['pom.xml', 'README.md', '.gitignore']]
for name in ['src', 'docs', 'scripts', 'ops', 'python-assistant', 'evaluation', 'tests']:
    files.extend(p for p in (root / name).rglob('*') if p.is_file() and '__pycache__' not in p.parts and p.suffix != '.pyc')
for name in ['result-summary.json', 'browser-tests.json', 'python-live-summary.json', 'python-tests.txt',
             'dashboard-desktop.png', 'dashboard-mobile.png', 'login-desktop.png', 'report-desktop.png',
             'phase6-b1-summary.json', 'phase6-b2-summary.json', 'phase6-b3-offline-quality.json',
             'phase6-c-docx-summary.json', 'phase6-c4-summary.json']:
    files.append(root / 'verification' / name)
for name in ['phase6-b2', 'phase6-c-docx', 'phase6-c4', 'p0-p3', 'p4', 'p4-recovery', 'p4-ops']:
    files.extend(p for p in (root / 'verification' / name).rglob('*') if p.is_file() and p.suffix in ['.json', '.png'])
for name in ['p2-invitations', 'p5-approval', 'p5-quality', 'p3-journal', 'p4-model', 'p4-capacity', 'ai-assistant']:
    files.extend(p for p in (root / 'verification' / name).rglob('*')
                 if p.is_file() and p.suffix in ['.json', '.png'] and p.name not in ['package-verification.json', 'private-values-scan.json'])
files.append(root / 'verification' / 'p0-p3' / 'worktree-baseline.txt')
files.extend(p for p in (root / 'verification' / 'p0-p3' / 'third-party-notices').rglob('*') if p.is_file())
for name in ['p4-recovery', 'p4-ops']:
    for directory in ['third-party-notices', 'tool-notices']:
        files.extend(p for p in (root / 'verification' / name / directory).rglob('*') if p.is_file())
with ZipFile(out, 'w', ZIP_DEFLATED) as archive:
    for p in sorted(set(files)):
        relative = p.relative_to(root)
        assert not any(x in relative.parts for x in ['.runtime', '.runtime-v6', 'target', 'node_modules'])
        archive.write(p, Path(root.name) / relative)
with ZipFile(out) as archive:
    assert archive.testzip() is None
sha = hashlib.sha256(out.read_bytes()).hexdigest()
out.with_suffix(out.suffix + '.sha256').write_text(f'{sha}  {out.name}\n', encoding='utf-8')
print(f'Created source archive: {out.name}; {len(set(files))} files; {out.stat().st_size} bytes')
print(f'SHA256: {sha}')
