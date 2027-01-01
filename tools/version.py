#!/usr/bin/env python3
"""Records a release in public/version.json, which the installed apps read to learn they are out of date.
usage: version.py android|windows key=value ..."""
import json, os, sys
p = os.path.join(os.path.dirname(__file__), '..', 'public', 'version.json')
d = json.load(open(p)) if os.path.exists(p) else {}
d[sys.argv[1]] = {k: int(v) if k == 'code' else v for k, v in (a.split('=', 1) for a in sys.argv[2:])}
json.dump(d, open(p, 'w'), indent=1)
