"""Reject real copied WASM/JNI bundles after file loss, mutation or source drift."""
import importlib.util,json,shutil,tempfile
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('provenance',ROOT/'scripts/provenance.py');module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
parent=(ROOT/'output').resolve();parent.mkdir(exist_ok=True)
checks=[]
with tempfile.TemporaryDirectory(prefix='provenance-check-',dir=parent) as tmp:
    root=Path(tmp).resolve();assert parent in root.parents
    for target in ('web','android'):
        manifest=module.verify(ROOT,target)
        for name in manifest['sources']:
            path=root/name;path.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(ROOT/name,path)
        for name in [*manifest['artifacts'],'provenance.json']:
            path=root/'build'/target/name;path.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(ROOT/'build'/target/name,path)
        module.verify(root,target);checks.append(target+': valid')
        artifact=root/'build'/target/next(iter(manifest['artifacts']))
        original=artifact.read_bytes();artifact.write_bytes(original+b'changed')
        try:module.verify(root,target)
        except ValueError:checks.append(target+': corruption rejected')
        else:raise AssertionError('Corrupt artifact accepted')
        artifact.unlink()
        try:module.verify(root,target)
        except FileNotFoundError:checks.append(target+': missing rejected')
        else:raise AssertionError('Missing artifact accepted')
        artifact.write_bytes(original)
        source=root/'src/lib.rs';before=source.read_bytes();source.write_bytes(before+b'\n// source changed\n')
        try:module.verify(root,target)
        except ValueError:checks.append(target+': stale source rejected')
        else:raise AssertionError('Stale source accepted')
        source.write_bytes(before)
print(json.dumps({'checks':checks,'passed':len(checks)},indent=2))
