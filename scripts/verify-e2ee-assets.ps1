param([ValidateSet('web','android','all')][string]$Target='all')
$ErrorActionPreference='Stop'
$cryptoRoot=Join-Path (Split-Path $PSScriptRoot -Parent) 'crypto/mango-e2ee'
function FileHash([string]$Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() }
$sources=@{}
foreach($name in @('Cargo.toml','Cargo.lock','rust-toolchain.toml','scripts/build.sh','scripts/provenance.py')) {
    $sources[$name]=FileHash (Join-Path $cryptoRoot $name)
}
foreach($pair in @(@('src','*.rs'),@('web','*.mjs'))) {
    Get-ChildItem -LiteralPath (Join-Path $cryptoRoot $pair[0]) -Recurse -Filter $pair[1] -File | ForEach-Object {
        $name=$_.FullName.Substring($cryptoRoot.Length+1).Replace('\','/')
        $sources[$name]=FileHash $_.FullName
    }
}
$targets=if($Target -eq 'all'){@('web','android')}else{@($Target)}
foreach($kind in $targets) {
    $folder=Join-Path $cryptoRoot "build/$kind"
    $manifest=Get-Content -LiteralPath (Join-Path $folder 'provenance.json') -Raw -Encoding utf8 | ConvertFrom-Json
    if($manifest.format -ne 1 -or $manifest.target -ne $kind){throw 'Invalid E2EE build manifest'}
    $properties=@($manifest.sources.PSObject.Properties)
    if($properties.Count -ne $sources.Count){throw "E2EE source set changed: rebuild $kind"}
    foreach($property in $properties){if($sources[$property.Name] -ne $property.Value){throw "E2EE source changed ($($property.Name)): rebuild $kind"}}
    $expected=if($kind -eq 'web'){@('mango_e2ee.js','mango_e2ee_bg.wasm','mango_e2ee.d.ts','mango_e2ee_bg.wasm.d.ts')}else{@('arm64-v8a/libmango_e2ee.so')}
    if(@($manifest.artifacts.PSObject.Properties).Count -ne $expected.Count){throw 'Invalid E2EE artifact set'}
    foreach($name in $expected){if((FileHash (Join-Path $folder $name)) -ne $manifest.artifacts.$name){throw "E2EE artifact changed ($name): rebuild $kind"}}
    Write-Output "Verified $kind E2EE assets against local source hashes."
}
