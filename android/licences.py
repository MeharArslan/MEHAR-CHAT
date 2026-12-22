#!/usr/bin/env python3
"""Reads the licence of every library in the release APK from the POM files Gradle downloaded. Usage: licences.py <dependencies.txt>"""
import glob, os, re, sys, xml.etree.ElementTree as ET
root = os.path.expanduser('~/.gradle/caches/modules-2/files-2.1'); found = {}
for l in open(sys.argv[1]):
    m = re.search(r'--- ([\w.-]+):([\w.-]+)(?::([\w.{}-]+))?(?: -> (?:([\w.-]+):([\w.-]+):)?([\w.-]+))?', l)
    if m and not l.strip().startswith('project') and 'project :' not in l: found[(m[4] or m[1], m[5] or m[2])] = (m[6] or m[3] or '').strip()
def lic(g, a, v, depth=0):
    for f in glob.glob(f'{root}/{g}/{a}/{v}/*/*.pom'):
        x = ET.parse(f).getroot(); ns = {'m': x.tag.split('}')[0][1:]} if '}' in x.tag else {'m': ''}
        n = [(e.findtext('m:name', '', ns) or e.findtext('m:url', '', ns)).strip() for e in x.findall('m:licenses/m:license', ns)]
        if n: return ' / '.join(n)
        p = x.find('m:parent', ns)
        if p is not None and depth < 4: return lic(p.findtext('m:groupId', '', ns), p.findtext('m:artifactId', '', ns), p.findtext('m:version', '', ns), depth + 1)
    return 'UNKNOWN'
by = {}
for (g, a), v in sorted(found.items()): by.setdefault(lic(g, a, v), []).append(f'{g}:{a}:{v}')
for k, l in sorted(by.items(), key=lambda x: -len(x[1])): print(f'LICENCE {k}: {len(l)}'); print('\n'.join('   ' + x for x in l) if 'Apache' not in k else '   ' + ', '.join(sorted({x.split(":")[0] for x in l})))
bad = [k for k in by if re.search(r'\bA?GPL|\bLGPL|Affero|GNU (General|Lesser)|Mozilla|MPL', k)]
sys.exit(f'copyleft licence: {[(k, by[k]) for k in bad]}' if bad else 0)
