@echo off
setlocal
set "NUVIO_TEST_EXE=%~dp0NuvioRustTest.exe"
set "NUVIO_TEST_MODE=Rust"
if /i "%~1"=="Kotlin" set "NUVIO_TEST_MODE=Kotlin"
powershell.exe -NoProfile -NonInteractive -WindowStyle Hidden -Command "$ErrorActionPreference='Stop'; $mode=$env:NUVIO_TEST_MODE; $exe=$env:NUVIO_TEST_EXE; $dir=Join-Path $env:LOCALAPPDATA 'NuvioRustTest'; [IO.Directory]::CreateDirectory($dir) | Out-Null; $log=Join-Path $dir 'resources.csv'; if ((Test-Path $log) -and (Get-Item $log).Length -gt 4194304) { Move-Item -LiteralPath $log -Destination ($log+'.previous') -Force }; $app=Start-Process -FilePath $exe -WorkingDirectory (Split-Path $exe) -ArgumentList ('--'+$mode.ToLowerInvariant()) -PassThru; $timer=[Diagnostics.Stopwatch]::StartNew(); $last=0; $cpu=0; while (!$app.WaitForExit(5000)) { $app.Refresh(); if($app.HasExited){break}; $now=$timer.Elapsed.TotalSeconds; $used=$app.TotalProcessorTime.TotalSeconds; [pscustomobject]@{utc=[DateTime]::UtcNow.ToString('s');mode=$mode;pid=$app.Id;seconds=[math]::Round($now,1);cpu_percent=[math]::Round(100*($used-$cpu)/(($now-$last)*[Environment]::ProcessorCount),2);ram_MiB=[math]::Round($app.WorkingSet64/1MB,1);peak_MiB=[math]::Round($app.PeakWorkingSet64/1MB,1)} | Export-Csv -LiteralPath $log -NoTypeInformation -Append; $last=$now; $cpu=$used }"

