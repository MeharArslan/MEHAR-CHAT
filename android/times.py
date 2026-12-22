"""Prints where the build time went, from Gradle's own --profile report."""
import glob, re, sys, html
f = sorted(glob.glob('build/reports/profile/*.html'))[-1]; t = open(f).read()
def secs(s): return sum(float(n) * {'h': 3600, 'm': 60, 's': 1}[u] for n, u in re.findall(r'([\d.]+)(h|m|s)(?!\w)', s))
rows = re.findall(r'<td class="indentPath">\s*(:[^<]+?)\s*</td>\s*<td class="numeric">\s*([^<]+?)\s*</td>\s*<td>\s*([^<]*?)\s*</td>', t)
summary = re.findall(r'<td>\s*(Total Build Time|Startup|Settings and buildSrc|Loading Projects|Configuring Projects|Artifact Transforms|Task Execution)\s*</td>\s*<td class="numeric">\s*([^<]+?)\s*</td>', t)
for k, v in summary: print(f'{secs(v):7.1f}s  {k}')
kinds = {'Kotlin and KSP': r'compile\w*Kotlin|ksp', 'R8 (shrink and optimise)': r'minify|R8', 'Lint': r'lint', 'Dex, resources and packaging': r'package|dex|merge|resource|assets|link|compress|shrink|baseline|art', 'Java': r'JavaWithJavac'}
tot = {}
for n, d, r in rows:
    k = next((k for k, p in kinds.items() if re.search(p, n, re.I)), 'Other'); tot[k] = tot.get(k, 0) + secs(d)
print('\nTask time by kind (tasks run side by side, so this adds up to more than the clock):')
for k, v in sorted(tot.items(), key=lambda x: -x[1]): print(f'{v:7.1f}s  {k}')
hits = sum('CACHE' in r for *_, r in rows); print(f'\n{len(rows)} tasks, {hits} from the build cache, {sum("UP-TO-DATE" in r for *_, r in rows)} up to date')
print('\nSlowest tasks:'); [print(f'{secs(d):7.1f}s  {n}  {r}') for n, d, r in sorted(rows, key=lambda x: -secs(x[1]))[:14]]
