$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$lib=(Get-ChildItem "$env:windir/Microsoft.NET/assembly/GAC_MSIL/System.Management.Automation" -Filter System.Management.Automation.dll -Recurse | Select-Object -First 1).FullName
$csc="$env:windir/Microsoft.NET/Framework64/v4.0.30319/csc.exe"
& $csc /nologo /target:winexe /platform:x64 /optimize+ /win32manifest:admin.manifest /resource:setup.ps1,setup.ps1 "/reference:$lib" /out:HomeDisc-Setup.exe DiscSetup.cs
if($LASTEXITCODE){throw 'Compilation failed'}
& $csc /nologo /target:exe /platform:x64 /resource:setup.ps1,setup.ps1 "/reference:$lib" /out:Check.exe DiscSetup.cs
