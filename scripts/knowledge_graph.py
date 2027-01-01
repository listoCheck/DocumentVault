"""Check graph freshness and refresh code without hiding pending semantic work."""
import json
import os
import re
import subprocess
import sys
from pathlib import Path

from graphify.detect import detect_incremental

ROOT = Path(__file__).resolve().parents[1]


def repair_html():
    """Avoid vis-network's recursive Barnes-Hut overflow on this graph.

    Run after every export and during freshness checks, since Graphify's Git
    hooks can regenerate the upstream template independently of this script.
    """
    html_path = ROOT / 'graphify-out/graph.html'
    if not html_path.is_file():
        return
    html = html_path.read_text(encoding='utf-8')
    if "solver: 'forceAtlas2Based'" not in html:
        return
    replacement = """  physics: {
    enabled: true,
    solver: 'repulsion',
    repulsion: { nodeDistance: 110, centralGravity: 0.03, springLength: 120, springConstant: 0.03, damping: 0.3 },
    stabilization: { iterations: 100, fit: true },
  },
  interaction: {"""
    repaired, count = re.subn(r'  physics: \{.*?  interaction: \{',
                              lambda match: replacement, html, count=1, flags=re.S)
    if count != 1:
        raise RuntimeError('Graphify HTML template changed; cannot apply layout repair safely.')
    html_path.write_text(repaired, encoding='utf-8')


def main():
    os.chdir(ROOT)
    if not Path('graphify-out/graph.json').is_file():
        raise SystemExit('Graph missing: run $graphify on this repository first.')
    repair_html()
    if sys.argv[1] == 'vocab':
        data = json.loads(Path('graphify-out/graph.json').read_text(encoding='utf-8'))
        vocabulary = set()
        for node in data['nodes']:
            for word in re.findall(r'[^\W\d_]+', node.get('label', ''), re.UNICODE):
                parts = re.findall(r'[A-Z]+(?=[A-Z][a-z])|[A-Z]?[a-z]+|[A-Z]+', word) or [word]
                vocabulary.update(part.casefold() for part in parts if 3 <= len(part) <= 30)
        terms = sys.argv[2].casefold().split() if len(sys.argv) > 2 else []
        if not terms:
            raise SystemExit('Supply -Question with candidate Russian/English terms; full vocabulary output is intentionally disabled.')
        matches = sorted(token for token in vocabulary if any(term in token or token in term for term in terms))
        print(json.dumps({'terms': matches[:40], 'total_matches': len(matches)}, ensure_ascii=True))
        return
    # Each tier has its own hashes. Check both: a matching semantic hash must
    # not mask an outdated AST hash, or vice versa.
    scans = {tier: detect_incremental(ROOT, kind=tier) for tier in ('ast', 'semantic')}
    code = scans['ast'].get('new_files', {}).get('code', [])
    semantics = [f for kind, files in scans['semantic'].get('new_files', {}).items()
                 if kind != 'code' for f in files]
    deleted = sorted(set(f for scan in scans.values() for f in scan.get('deleted_files', [])))
    print(json.dumps({'changed_code': code, 'pending_semantic': semantics,
                      'deleted': deleted, 'fresh': not (code or semantics or deleted)},
                     ensure_ascii=True, separators=(',', ':')))
    if sys.argv[1] == 'check':
        return
    if semantics:
        raise SystemExit('Run $graphify --update for changed documents/images before updating code.')
    if code or deleted:
        subprocess.run([sys.executable, '-m', 'graphify', 'update', str(ROOT)], check=True)
        subprocess.run([sys.executable, '-m', 'graphify', 'export', 'html'], check=True)
        repair_html()
    else:
        print('Graph is current; no rebuild needed.')


if __name__ == '__main__':
    main()
