"""Local build provenance: detect stale/missing crypto assets, not a signature authority."""
import argparse,hashlib,json,subprocess
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]
def digest(path):
    with path.open('rb') as stream:return hashlib.file_digest(stream,'sha256').hexdigest()
def sources(root):
    files=[root/name for name in ('Cargo.toml','Cargo.lock','rust-toolchain.toml','scripts/build.sh','scripts/provenance.py')]
    files+=sorted((root/'src').rglob('*.rs'))+sorted((root/'web').rglob('*.mjs'))
    return {file.relative_to(root).as_posix():digest(file) for file in sorted(files)}
def artifacts(root,target):
    names=['mango_e2ee.js','mango_e2ee_bg.wasm','mango_e2ee.d.ts','mango_e2ee_bg.wasm.d.ts'] if target=='web' else ['arm64-v8a/libmango_e2ee.so']
    return {name:digest(root/'build'/target/name) for name in names}
def verify(root,target):
    saved=json.loads((root/'build'/target/'provenance.json').read_text())
    if saved.get('format')!=1 or saved.get('target')!=target:raise ValueError('Unsupported build manifest')
    if saved.get('sources')!=sources(root):raise ValueError('Crypto sources changed: rebuild '+target)
    if saved.get('artifacts')!=artifacts(root,target):raise ValueError('Crypto artifact missing or modified: rebuild '+target)
    return saved
def main():
    parser=argparse.ArgumentParser();parser.add_argument('mode',choices=['write','verify']);parser.add_argument('target',choices=['web','android']);parser.add_argument('--root',type=Path,default=ROOT);args=parser.parse_args()
    if args.mode=='write':
        record={'format':1,'target':args.target,'sources':sources(args.root),'artifacts':artifacts(args.root,args.target),'rustc':subprocess.check_output(['rustc','-Vv'],text=True).strip()}
        (args.root/'build'/args.target/'provenance.json').write_text(json.dumps(record,sort_keys=True,indent=2)+'\n')
    verify(args.root,args.target);print('Verified '+args.target+' crypto artifacts against local source hashes')
if __name__=='__main__':main()
