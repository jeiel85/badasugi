# CrispASR (MIT, https://github.com/CrispStrobe/CrispASR) - the Cohere Transcribe 2 engine, loaded at run time
# from <app>\crispasr\crispasr.dll (badasugi_core::asr::cohere). Shared by smoke.ps1 and release.ps1:
#   . scripts/crispasr.ps1; $bin = Build-CrispAsr; Copy-CrispAsr -To <dir>
#
# - Pinned to a tag and commit; the source is cloned once into $env:CRISPASR_DIR\src (default <drive of the cargo
#   target dir>:\crisp) and built in ...\b with Ninja and Vulkan. Keep the folder short: ggml's Vulkan shader
#   generator is a nested CMake project with very deep paths (same as the app's own Vulkan build).
# - -j 1: the shader generator runs out of memory with parallel jobs on a 16 GB PC.
# - Moving to a newer version: docs/CRISPASR.md
# - GGML_NATIVE=OFF: ggml-cpu is built for the AVX2 baseline, not for the CPU of the build PC (the DLL ships to
#   other PCs, and ggml-cpu is loaded even when the GPU does the work).
# Needs the Visual Studio developer environment and the Vulkan SDK (Use-BuildEnv -Gpu sets both up).

$CrispAsrTag = "v0.8.57"
$CrispAsrCommit = "328e046a018610c4ac0354b1cc0d6fe2a9694f8e"
# The DLLs the app needs (crispasr.dll and the ggml it is linked against); whisper.dll is a copy for other tools
$CrispAsrFiles = @("crispasr.dll", "ggml.dll", "ggml-base.dll", "ggml-cpu.dll", "ggml-vulkan.dll")

function Get-CrispAsrDir {
    if ($env:CRISPASR_DIR) { return $env:CRISPASR_DIR }
    $target = if ($env:CARGO_TARGET_DIR) { $env:CARGO_TARGET_DIR } else { (Get-Location).Path }
    return (Join-Path ([IO.Path]::GetPathRoot([IO.Path]::GetFullPath($target))) "crisp")
}

# Builds (or reuses) the CrispASR DLLs and returns the folder they are in (tool output goes to the host, not the result)
function Build-CrispAsr {
    $dir = Get-CrispAsrDir
    $src = Join-Path $dir "src"
    $build = Join-Path $dir "b"
    if (-not (Test-Path (Join-Path $src ".git"))) {
        git clone --depth 1 --branch $CrispAsrTag --recurse-submodules https://github.com/CrispStrobe/CrispASR.git $src | Out-Host
        if ($LASTEXITCODE -ne 0) { throw "CrispASR clone failed" }
    }
    $head = (git -C $src rev-parse HEAD).Trim()
    if ($head -ne $CrispAsrCommit) {
        throw "CrispASR source at $src is $head, expected $CrispAsrTag ($CrispAsrCommit) - check it out or set CRISPASR_DIR"
    }
    $flags = @("-DCMAKE_BUILD_TYPE=Release", "-DBUILD_SHARED_LIBS=ON", "-DGGML_VULKAN=ON", "-DGGML_CUDA=OFF", "-DGGML_NATIVE=OFF")
    # Reconfigure when the pinned commit or the flags change (an old cache would keep e.g. GGML_NATIVE=ON)
    $stamp = Join-Path $build "badasugi-stamp.txt"
    $want = "$CrispAsrCommit $($flags -join ' ')"
    if (-not (Test-Path $stamp) -or (Get-Content $stamp -Raw).Trim() -ne $want) {
        Remove-Item (Join-Path $build "CMakeCache.txt") -ErrorAction SilentlyContinue
        cmake -G Ninja -S $src -B $build @flags | Out-Host
        if ($LASTEXITCODE -ne 0) { throw "CrispASR configure failed" }
    }
    cmake --build $build --target crispasr-lib -j 1 | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "CrispASR build failed" }
    Set-Content $stamp $want
    $bin = Join-Path $build "bin"
    foreach ($f in $CrispAsrFiles) {
        if (-not (Test-Path (Join-Path $bin $f))) { throw "CrispASR build did not produce $f in $bin" }
    }
    Assert-CrispAsrExports $bin
    return $bin
}

# The app looks its functions up by name at run time, so a renamed one would only show up on the user's PC as
# "engine file does not match". Compare the names in cohere.rs with what the built DLL exports.
function Assert-CrispAsrExports([string]$Bin) {
    $rs = Get-Content (Join-Path $PSScriptRoot "..\crates\badasugi-core\src\asr\cohere.rs") -Raw
    $want = [regex]::Matches($rs, 'sym!\("(\w+)"\)') | ForEach-Object { $_.Groups[1].Value }
    if (-not $want) { throw "no CrispASR function names found in cohere.rs" }
    $out = dumpbin /nologo /exports (Join-Path $Bin "crispasr.dll")
    if ($LASTEXITCODE -ne 0) { throw "dumpbin failed on crispasr.dll" }
    $have = [System.Collections.Generic.HashSet[string]]::new([string[]]($out | ForEach-Object { if ($_ -match '^\s+\d+\s+[0-9A-F]+\s+[0-9A-F]+\s+(\w+)') { $Matches[1] } }))
    $missing = $want | Where-Object { -not $have.Contains($_) }
    if ($missing) { throw "crispasr.dll does not export: $($missing -join ', ') - see docs/CRISPASR.md" }
    Write-Host "crispasr.dll exports all $(@($want).Count) functions the app uses"
}

# Copies the DLLs next to a non-bundled build (target\release\crispasr) - the app looks in <exe dir>\crispasr
function Copy-CrispAsr([string]$From, [string]$To) {
    New-Item -ItemType Directory -Force $To | Out-Null
    foreach ($f in $CrispAsrFiles) { Copy-Item (Join-Path $From $f) $To -Force }
}

# tauri bundle.resources map: the DLLs go to <install dir>\crispasr\
function Get-CrispAsrResources([string]$From) {
    $map = [ordered]@{}
    foreach ($f in $CrispAsrFiles) { $map[(Join-Path $From $f).Replace('\', '/')] = "crispasr/$f" }
    return $map
}
