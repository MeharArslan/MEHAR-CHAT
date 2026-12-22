#!/usr/bin/env python3
"""Lists every Rust crate inside the phone library with its licence, and writes the notices shown in the app."""
import json, os, re, subprocess, sys
here = os.path.dirname(os.path.abspath(__file__)); native = here + '/native'; out = here + '/../data/src/main/assets/open-source-licences.txt'
run = lambda *a: subprocess.run(a, cwd=native, check=True, capture_output=True, text=True).stdout
used = set()
for t in ('aarch64-linux-android', 'armv7-linux-androideabi', 'x86_64-linux-android'):
    used |= {tuple(l.split()[:2]) for l in run('cargo', 'tree', '--locked', '--target', t, '-e', 'normal', '--prefix', 'none', '--format', '{p}').splitlines() if l}
pk = {(p['name'], 'v' + p['version']): p for p in json.loads(run('cargo', 'metadata', '--locked', '--format-version', '1'))['packages']}
rows, texts = [], {}
for k in sorted(used):
    p = pk[k]
    if p['name'] == 'mehar-olm': continue
    d = os.path.dirname(p['manifest_path']); fs = sorted(f for f in os.listdir(d) if re.match(r'(LICEN[SC]E|COPYING|NOTICE|COPYRIGHT)', f, re.I) and os.path.isfile(d + '/' + f))
    # Where a choice is offered, MEHAR CHAT uses Apache-2.0 or MIT.
    lic = p['license']; dual = [f for f in fs if 'MIT' in f.upper()] if re.search(r'MIT', lic) and ' OR ' in lic.replace('/', ' OR ') else []
    for f in (dual or fs):
        t = re.sub(r'\n\s*\n', '\n', open(d + '/' + f, errors='replace').read()).strip()
        texts.setdefault(t, []).append(f"{p['name']} {p['version']}")
    rows.append((p['name'], p['version'], lic, ', '.join(dual or fs) or 'none in package', p['repository'] or ''))
os.makedirs(os.path.dirname(out), exist_ok=True)
with open(out, 'w') as f:
    f.write('MEHAR CHAT uses vodozemac (Matrix Olm), licensed under Apache-2.0, and the Rust packages listed here.\n\n' + '\n'.join(f'{n} {v}: {l}' for n, v, l, _, _ in rows))
    for t, who in sorted(texts.items(), key=lambda x: x[1]): f.write('\n\n' + ', '.join(who) + '\n' + t)
md = here + '/../../docs/RUST-DEPENDENCIES.md'
open(md, 'w').write(f'# Rust packages inside the phone library\n\nGenerated from `Cargo.lock` by `android/olm/notices.py`. {len(rows)} packages, build-time macros included.\n\n| Package | Version | Licence | Licence files |\n|---|---|---|---|\n' + '\n'.join(f'| {n} | {v} | {l} | {f} |' for n, v, l, f, _ in rows) + '\n')
with open(out, 'a') as f: f.write('\n\nEmoji list: emojibase-data 16.0.3\n\n' + open(here + '/../licences-extra/emojibase-MIT.txt').read() + '\n\nMap pictures: (c) OpenStreetMap contributors, openstreetmap.org/copyright. Icons: Material Icons, Apache License 2.0.\n')
print(len(rows), 'packages;', 'without a licence file:', [r[0] for r in rows if r[3].startswith('none')])
bad = [r[:3] for r in rows if re.search(r'GPL|MPL|EPL|CDDL|SSPL|Proprietary', r[2])]
sys.exit(f'copyleft or unknown licence: {bad}' if bad else 0)
