# Deploy one CPU model. The DirectML graph reads the same weights via ONNX external_data.
function Copy-GovorunV4Packages {
    param([string]$Directory, [string]$Cache)
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $packages = @(
        @{ Id='Microsoft.ML.OnnxRuntime.DirectML'; Version='1.24.4';
           Hash='57e9f11b73437bef7a309496135d4c1f96b1a8e9ddba60013fa27bfc1d788681'; Files=@{
             'runtimes/win-x64/native/onnxruntime.dll'='onnxruntime.dll'
             'runtimes/win-x64/native/onnxruntime_providers_shared.dll'='onnxruntime_providers_shared.dll'
             'LICENSE'='LICENSES\ONNX-Runtime-DirectML.txt'
             'ThirdPartyNotices.txt'='LICENSES\ONNX-Runtime-DirectML-Notices.txt'
           }}
        @{ Id='Microsoft.AI.DirectML'; Version='1.15.4';
           Hash='4e7cb7ddce8cf837a7a75dc029209b520ca0101470fcdf275c1f49736a3615b9'; Files=@{
             'bin/x64-win/DirectML.dll'='DirectML.dll'
             'LICENSE.txt'='LICENSES\Microsoft-DirectML.txt'
             'ThirdPartyNotices.txt'='LICENSES\Microsoft-DirectML-Notices.txt'
           }}
    )
    [IO.Directory]::CreateDirectory($Cache) | Out-Null
    foreach ($item in $packages) {
        $id = $item.Id.ToLowerInvariant()
        $filename = "$id.$($item.Version).nupkg"
        $package = Join-Path $Cache $filename
        if (!(Test-Path -LiteralPath $package)) {
            $temp = "$package.$([Guid]::NewGuid()).tmp"
            try {
                Invoke-WebRequest -UseBasicParsing -Uri "https://api.nuget.org/v3-flatcontainer/$id/$($item.Version)/$filename" -OutFile $temp
                if ((Get-FileHash -LiteralPath $temp).Hash -ne $item.Hash) { throw "Invalid NuGet digest for $id" }
                [IO.File]::Move($temp, $package)
            } finally {
                if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp }
            }
        }
        if ((Get-FileHash -LiteralPath $package).Hash -ne $item.Hash) { throw "Invalid cached NuGet package $id" }
        $zip = [IO.Compression.ZipFile]::OpenRead($package)
        try {
            foreach ($entry in $item.Files.GetEnumerator()) {
                $file = $zip.GetEntry($entry.Key)
                if (!$file) { throw "Missing file from pinned package $id" }
                [IO.Compression.ZipFileExtensions]::ExtractToFile($file, (Join-Path $Directory $entry.Value))
            }
        } finally { $zip.Dispose() }
    }
}

function New-GovorunV4Assets {
    param([string]$Directory, [string]$Gate, [string]$AndroidAssets, [string]$GraphDirectory, [string]$Cache)
    $stage = "$Directory.stage-$([Guid]::NewGuid())"
    if (Test-Path -LiteralPath $Directory) { throw 'Runtime asset output must be new' }
    $models = @{
        'encoder.int8.onnx'='1af20471da2556a18af2438b0729c62a020475f72b2f4fce5e01b6fc8f4357c3'
        'decoder.onnx'='db691eda65d762e8aeab25b58ccbc6d23d535ff584823b25b8de59d4441df26c'
        'tokens.txt'='612c6364586d5f263bff74576767e4282729f1bc7ff89d112ac2300cead6f0d9'
        'silero_vad.onnx'='59892301a48e373121ff29ef512598b4e5ff7ebba1a461e05d490fb3c21b354b'
    }
    try {
        [IO.Directory]::CreateDirectory("$stage\Models") | Out-Null
        Copy-Item -LiteralPath "$Gate\LICENSES" -Destination "$stage\LICENSES" -Recurse
        Copy-Item -LiteralPath "$Gate\THIRD_PARTY_LICENSES.txt" -Destination $stage
        Copy-Item -LiteralPath "$AndroidAssets\third_party_licenses.txt" -Destination "$stage\LICENSES\bundled-models.txt"
        foreach ($name in $models.Keys) {
            $source = if ($name -eq 'silero_vad.onnx') { Join-Path $AndroidAssets $name }
                      else { Join-Path "$AndroidAssets\models\gigaam-v4" $name }
            if ((Get-FileHash -LiteralPath $source).Hash -ne $models[$name]) { throw "Invalid v4 model $name" }
            Copy-Item -LiteralPath $source -Destination "$stage\Models"
        }
        $sherpa = Join-Path $Gate 'Native\vad\sherpa-onnx-c-api.dll'
        if ((Get-FileHash -LiteralPath $sherpa).Hash -ne $GovorunVadHashes['sherpa-onnx-c-api.dll']) { throw 'Invalid VAD runtime' }
        Copy-Item -LiteralPath $sherpa -Destination $stage
        $fixtures = @{
            'benchmark.wav'='d8aaaa18a5098d7c6de0595ae7ac1e64cacd0d4022af3595213bdaf23be77e69'
            'benchmark_long.wav'='1868ece0195dfa9fc2394be24865d1133c8452a8292a397db45ba8c3ed9e01e3'
        }
        [IO.Directory]::CreateDirectory("$stage\Benchmark") | Out-Null
        foreach ($name in $fixtures.Keys) {
            $source = Join-Path "$Gate\Assets\Benchmark" $name
            if ((Get-FileHash -LiteralPath $source).Hash -ne $fixtures[$name]) { throw "Invalid benchmark recording $name" }
            Copy-Item -LiteralPath $source -Destination "$stage\Benchmark"
        }
        Copy-GovorunV4Packages -Directory $stage -Cache $Cache
        $graphs = @{
            'frontend.onnx' = 'fb5417a0b30e2f0d459b25c7a7aa14929ac10a93b802d188155394f2b8650288'
            'encoder-1200.onnx' = '49d007030c7cf92e30f464001fcf2164b23923ce996af61230377595d4007cb2'
            'encoder-3001.onnx' = 'caef22a3a0e3f2a3c5fd46c178c9cc893366ed8b1bcb468f824a6c3f4c6a56fd'
        }
        foreach ($name in $graphs.Keys) {
            $inputStream = [IO.File]::OpenRead((Join-Path $GraphDirectory "$name.gz"))
            try {
                $stream = [IO.Compression.GZipStream]::new($inputStream, [IO.Compression.CompressionMode]::Decompress)
                try {
                    $out = [IO.File]::Create((Join-Path "$stage\Models" $name))
                    try { $stream.CopyTo($out) } finally { $out.Dispose() }
                } finally { $stream.Dispose() }
            } finally { $inputStream.Dispose() }
            if ((Get-FileHash -LiteralPath (Join-Path "$stage\Models" $name)).Hash -ne $graphs[$name]) {
                throw "Invalid DirectML asset: $name"
            }
        }
        Move-Item -LiteralPath $stage -Destination $Directory
    } finally {
        if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
    }
}
