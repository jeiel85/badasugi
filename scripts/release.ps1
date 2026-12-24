# Badasugi release: preflight -> phone build -> smoke -> PC build -> sign -> latest.json -> tag -> GitHub release
#
#   pwsh scripts/release.ps1 -NotesFile notes.md            # build + upload (PC + phone APK)
#   pwsh scripts/release.ps1 -Notes "..." -NoUpload          # build only (dist/)
#   pwsh scripts/release.ps1 -Notes "..." -Cpu               # CPU-only build (no Vulkan SDK)
#   pwsh scripts/release.ps1 -Notes "..." -SkipPhone         # PC only (no phone APK in the release)
#
# Flow
#   1. Preflight before anything slow: signing key, tauri-cli, phone signing config, and when uploading:
#      gh login, release does not exist yet, clean tree, HEAD is on origin/main.
#      The release is pinned to this HEAD; an existing v<version> tag must already point at it.
#   2. Phone (mobile/): unit tests + GitHub APK + Play AAB, one task at a time (the Gradle daemon vanished twice
#      during R8 on a 16 GB PC), then `gradlew --stop` (the daemon holds ~3 GB RAM). Kotlin compiles inside the
#      Gradle daemon: a separate Kotlin daemon would outlive `--stop` and overlap the PC build. Incremental
#      compilation is off there: the state an in-process build leaves broke the next normal compile on that PC.
#      The APK and its .sha256 ("<hash>  <file>") go into the release; the AAB is uploaded to Play separately.
#   3. Smoke test and PC build. CARGO_BUILD_JOBS defaults to half the logical CPUs (min 2) when unset - full
#      parallelism ran out of paging file (os error 1455) on a 16 GB PC.
#   4. Tag: only when everything is built and signed, so a failed build leaves no tag without a release. An
#      annotated tag is created at the HEAD from step 1 and pushed (gh release create --verify-tag never makes
#      its own tag). If the upload itself fails, run again with -SkipBuild (same HEAD): the tag is reused.
#
# Requirements
#   - Updater signing key: $HOME\.tauri\badasugi.key (cargo tauri signer generate)
#     If you lose this key, already-installed apps cannot verify new updates. Back it up.
#   - Phone signing: mobile/release-signing.properties + mobile/play-upload-signing.properties (or the
#     BADASUGI_RELEASE_* / BADASUGI_PLAY_UPLOAD_* environment variables) - see mobile/app/build.gradle.kts.
#   - gh CLI login (for upload)
#   - The version comes from [workspace.package] version in Cargo.toml (the phone gets the same version).
#   - GPU (Vulkan) build is the default: needs the Vulkan SDK (https://vulkan.lunarg.com), the Visual Studio C++
#     tools and a short cargo target dir (CARGO_TARGET_DIR, e.g. D:\badasugi-gpu) - see scripts/build-env.ps1.
#     The app falls back to the CPU on PCs without a GPU or Vulkan driver; smoke.ps1 checks that too.

param(
    [string]$Notes = "",
    [string]$NotesFile = "",
    [switch]$NoUpload,
    [switch]$SkipBuild,
    [switch]$SkipSmoke,
    [switch]$SkipPhone,
    [switch]$Cpu
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$env:PATH = "$HOME\.cargo\bin;$env:PATH"
. (Join-Path $PSScriptRoot "build-env.ps1")
$targetDir = Use-BuildEnv -Gpu:(-not $Cpu)
. (Join-Path $PSScriptRoot "crispasr.ps1")
# GPU build: also the Cohere Transcribe 2 engine (CrispASR DLLs, bundled under <install dir>\crispasr)
$features = if ($Cpu) { @() } else { @("--features", "vulkan,cohere") }

$repo = "jeiel85/badasugi"
$version = (Select-String -Path Cargo.toml -Pattern '^version\s*=\s*"([^"]+)"' | Select-Object -First 1).Matches[0].Groups[1].Value
$tag = "v$version"
Write-Host "== Badasugi $tag" -ForegroundColor Cyan

# ---- Preflight: everything that can fail fast, before the smoke test and the long builds
$keyPath = Join-Path $HOME ".tauri\badasugi.key"
if (-not (Test-Path $keyPath)) { throw "Signing key not found: $keyPath" }
cargo tauri --version *> $null
if ($LASTEXITCODE -ne 0) { throw "tauri-cli not found (cargo install tauri-cli)" }

$mobile = Join-Path $root "mobile"
$apkOut = Join-Path $mobile "app\build\outputs\apk\github\release\app-github-release.apk"
$aabOut = Join-Path $mobile "app\build\outputs\bundle\playRelease\app-play-release.aab"
$apkName = "badasugi-android-$version.apk"
# Same rule as ChannelSigning.complete in mobile/app/build.gradle.kts: each value from the environment
# (<prefix>_<KEY>) or else the properties file; the keystore path is relative to mobile/. Returns what is missing.
function Get-MissingSigning([string]$Prefix, [string]$PropsFile) {
    $props = @{}
    if (Test-Path $PropsFile -PathType Leaf) {
        foreach ($line in Get-Content $PropsFile -Encoding UTF8) {
            if ($line -match '^\s*([^#!=:\s][^=:]*?)\s*[=:]\s*(.*?)\s*$') { $props[$Matches[1]] = $Matches[2] }
        }
    }
    $value = {
        param($key)
        $v = [Environment]::GetEnvironmentVariable("${Prefix}_$key")
        if ([string]::IsNullOrWhiteSpace($v)) { $v = $props["${Prefix}_$key"] }
        if ([string]::IsNullOrWhiteSpace($v)) { $null } else { $v }
    }
    $missing = @()
    foreach ($k in "STORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD") { if (-not (& $value $k)) { $missing += "${Prefix}_$k" } }
    $store = & $value "STORE_FILE"
    if (-not $store) {
        $missing += "${Prefix}_STORE_FILE"
    } else {
        $storePath = if ([IO.Path]::IsPathRooted($store)) { $store } else { Join-Path (Split-Path -Parent $PropsFile) $store }
        if (-not (Test-Path $storePath -PathType Leaf)) { $missing += "keystore not found: $storePath" }
    }
    return $missing
}

if (-not $SkipPhone) {
    # Without a complete signing config Gradle still succeeds but writes an unsigned APK/AAB - catch it here.
    foreach ($s in @(@{ Prefix = "BADASUGI_RELEASE"; File = "release-signing.properties" },
                     @{ Prefix = "BADASUGI_PLAY_UPLOAD"; File = "play-upload-signing.properties" })) {
        $missing = Get-MissingSigning $s.Prefix (Join-Path $mobile $s.File)
        if ($missing) {
            throw "phone signing incomplete (mobile/$($s.File) or $($s.Prefix)_*): $($missing -join ', ') - or run with -SkipPhone"
        }
    }
}

if (-not $NoUpload) {
    gh auth status *> $null
    if ($LASTEXITCODE -ne 0) { throw "gh CLI is not logged in (gh auth login)" }
    gh release view $tag --repo $repo *> $null
    if ($LASTEXITCODE -eq 0) { throw "release $tag already exists: https://github.com/$repo/releases/tag/$tag" }
    if (git status --porcelain) { throw "working tree is not clean - commit or stash first (the release is built from HEAD)" }
    git fetch origin main --tags --quiet
    if ($LASTEXITCODE -ne 0) { throw "git fetch failed" }
    $head = (git rev-parse HEAD).Trim()
    git merge-base --is-ancestor $head origin/main
    if ($LASTEXITCODE -ne 0) { throw "HEAD ($head) is not on origin/main - merge and push first" }

    # The tag is pushed after the build, but a tag that points elsewhere must stop us now, not 30 minutes later
    $tagCommit = git rev-parse -q --verify "refs/tags/$tag^{commit}" 2>$null
    if ($tagCommit -and $tagCommit.Trim() -ne $head) { throw "tag $tag points at $($tagCommit.Trim()), not HEAD $head" }
    Write-Host "releasing $head" -ForegroundColor Cyan
}

if (-not $env:CARGO_BUILD_JOBS) {
    $env:CARGO_BUILD_JOBS = [string][Math]::Max(2, [int][Math]::Floor([Environment]::ProcessorCount / 2))
}
Write-Host "CARGO_BUILD_JOBS=$($env:CARGO_BUILD_JOBS)"

# ---- Phone first (before the PC GPU build, which needs the RAM the Gradle daemon holds)
if (-not $SkipPhone -and -not $SkipBuild) {
    # Remove the previous outputs so a build that silently skips signing cannot ship an old file
    Remove-Item $apkOut, $aabOut -ErrorAction SilentlyContinue
    Push-Location $mobile
    try {
        .\gradlew.bat :app:testGithubDebugUnitTest :app:assembleGithubRelease :app:bundlePlayRelease "-Pbadasugi.version=$version" `
            --max-workers=1 "-Pkotlin.compiler.execution.strategy=in-process" "-Pkotlin.incremental=false"
        $phoneExit = $LASTEXITCODE
        .\gradlew.bat --stop | Out-Null
    } finally {
        Pop-Location
    }
    if ($phoneExit -ne 0) { throw "phone build failed" }
}
if (-not $SkipPhone) {
    if (-not (Test-Path $apkOut)) { throw "signed phone APK not found: $apkOut" }
    if (-not (Test-Path $aabOut)) { throw "Play AAB not found: $aabOut" }
}

# Smoke test first: the real app records/stops/saves/transcribes a test file in an isolated temp profile.
if (-not $SkipBuild -and -not $SkipSmoke) {
    $smokeArgs = @("-NoProfile", "-File", (Join-Path $PSScriptRoot "smoke.ps1"))
    if ($Cpu) { $smokeArgs += "-Cpu" }
    pwsh @smokeArgs
    if ($LASTEXITCODE -ne 0) { throw "smoke test failed - not releasing" }
}

# The signing key must never be visible to the build: every dependency's build.rs / proc-macro runs
# inside `cargo tauri build`. So build WITHOUT updater artifacts and with no key in the environment,
# then sign the installer in a separate step below.
Remove-Item Env:TAURI_SIGNING_PRIVATE_KEY, Env:TAURI_SIGNING_PRIVATE_KEY_PATH, Env:TAURI_SIGNING_PRIVATE_KEY_PASSWORD -ErrorAction SilentlyContinue
if (-not $SkipBuild) {
    $noSign = Join-Path ([IO.Path]::GetTempPath()) "badasugi-nosign.json"
    $bundleCfg = [ordered]@{ createUpdaterArtifacts = $false }
    if (-not $Cpu) { $bundleCfg.resources = Get-CrispAsrResources (Build-CrispAsr) }
    [IO.File]::WriteAllText($noSign, (@{ bundle = $bundleCfg } | ConvertTo-Json -Depth 4 -Compress))
    try {
        cargo tauri build --config $noSign @features
        if ($LASTEXITCODE -ne 0) { throw "build failed" }
    } finally {
        Remove-Item $noSign -ErrorAction SilentlyContinue
    }
}

$bundle = Join-Path $targetDir "release\bundle\nsis"
$setup = Get-ChildItem $bundle -Filter "*_${version}_x64-setup.exe" | Select-Object -First 1
if (-not $setup) { throw "installer not found in $bundle" }
$sigFile = "$($setup.FullName).sig"
# Sign only the finished installer (minisign). The key is read from the file by the signer itself.
Remove-Item $sigFile -ErrorAction SilentlyContinue
try {
    $env:TAURI_SIGNING_PRIVATE_KEY_PASSWORD = ""
    cargo tauri signer sign --private-key-path $keyPath --app-version $version $setup.FullName
    if ($LASTEXITCODE -ne 0) { throw "signing failed" }
} finally {
    Remove-Item Env:TAURI_SIGNING_PRIVATE_KEY_PASSWORD -ErrorAction SilentlyContinue
}
if (-not (Test-Path $sigFile)) { throw "signature not found: $sigFile" }

$dist = Join-Path $root "dist"
if (Test-Path $dist) { Remove-Item $dist -Recurse -Force }
New-Item -ItemType Directory $dist | Out-Null

$setupName = "Badasugi_${version}_x64-setup.exe"
$portableName = "Badasugi_${version}_x64-portable.zip"
Copy-Item $setup.FullName (Join-Path $dist $setupName)
Copy-Item $sigFile (Join-Path $dist "$setupName.sig")

# Portable: the exe (and the Cohere DLLs) (models are downloaded on first use; WebView2 ships with Windows 10/11)
$stage = Join-Path $dist "portable"
New-Item -ItemType Directory $stage | Out-Null
Copy-Item (Join-Path $targetDir "release\badasugi.exe") $stage
# GPU build: the Cohere engine DLLs next to the exe (the app looks in <exe dir>\crispasr)
if (-not $Cpu) { Copy-CrispAsr -From (Build-CrispAsr) -To (Join-Path $stage "crispasr") }
Compress-Archive -Path (Join-Path $stage "*") -DestinationPath (Join-Path $dist $portableName)
Remove-Item $stage -Recurse -Force

# Phone APK (GitHub channel): the app's own updater reads <apk>.sha256 as "<hash>  <file>" (two spaces, no '*')
if (-not $SkipPhone) {
    $apkDist = Join-Path $dist $apkName
    Copy-Item $apkOut $apkDist
    $apkHash = (Get-FileHash $apkDist -Algorithm SHA256).Hash.ToLower()
    [System.IO.File]::WriteAllText("$apkDist.sha256", "$apkHash  $apkName`n", (New-Object System.Text.UTF8Encoding($false)))
}

if ($NotesFile) { $Notes = Get-Content $NotesFile -Raw -Encoding UTF8 }
if (-not $Notes) { $Notes = "Badasugi $tag" }

# Updater manifest: the installed app reads releases/latest/download/latest.json
$signature = (Get-Content $sigFile -Raw).Trim()
$url = "https://github.com/$repo/releases/download/$tag/$setupName"
$manifest = [ordered]@{
    version   = $version
    notes     = $Notes.Trim()
    pub_date  = (Get-Date).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ssZ")
    platforms = [ordered]@{
        "windows-x86_64"      = [ordered]@{ signature = $signature; url = $url }
        "windows-x86_64-nsis" = [ordered]@{ signature = $signature; url = $url }
    }
}
$json = $manifest | ConvertTo-Json -Depth 5
[System.IO.File]::WriteAllText((Join-Path $dist "latest.json"), $json, (New-Object System.Text.UTF8Encoding($false)))

$sums = Get-ChildItem $dist -File | Where-Object { $_.Name -ne "SHA256SUMS.txt" -and $_.Extension -ne ".sha256" } | ForEach-Object {
    "{0}  {1}" -f (Get-FileHash $_.FullName -Algorithm SHA256).Hash.ToLower(), $_.Name
}
[System.IO.File]::WriteAllText((Join-Path $dist "SHA256SUMS.txt"), ($sums -join "`n") + "`n", (New-Object System.Text.UTF8Encoding($false)))

Get-ChildItem $dist | Format-Table Name, Length
if ($NoUpload) { Write-Host "dist/ ready (upload skipped)"; exit 0 }

$notesPath = Join-Path $dist "notes.md"
[System.IO.File]::WriteAllText($notesPath, $Notes, (New-Object System.Text.UTF8Encoding($false)))
$assets = Get-ChildItem $dist -File | Where-Object { $_.Name -ne "notes.md" } | ForEach-Object { $_.FullName }
# ---- Tag: pin the release to the HEAD checked in the preflight, even if the branch moved during the build
# (gh release create without a tag would tag the remote main tip *at upload time*)
if (-not $tagCommit) {
    git tag -a $tag $head -m "받아쓰기 $tag"
    if ($LASTEXITCODE -ne 0) { throw "git tag failed" }
}
git push origin "refs/tags/$tag"
if ($LASTEXITCODE -ne 0) { throw "git push $tag failed" }
Write-Host "tag $tag -> $head" -ForegroundColor Cyan

gh release create $tag @assets --repo $repo --title "받아쓰기 $tag" --notes-file $notesPath --latest --verify-tag
if ($LASTEXITCODE -ne 0) { throw "gh release failed" }
Write-Host "released: https://github.com/$repo/releases/tag/$tag" -ForegroundColor Green
if (-not $SkipPhone) {
    Write-Host "Play (separate step): pwsh ~/.claude/skills/play-publish/play-publish.ps1 -PackageName com.jeiel85.badasugi -AabPath `"$aabOut`" -VersionName $version -NotesKoFile <ko.txt> -NotesEnFile <en.txt>" -ForegroundColor Yellow
}
