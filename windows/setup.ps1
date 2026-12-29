param([string]$drive,[string]$mode,[bool]$known,[securestring]$secret,[bool]$allowFirewall)
$ErrorActionPreference='Stop'
$WarningPreference='SilentlyContinue'
$ProgressPreference='SilentlyContinue'
$user='photoapp'
$account="$env:COMPUTERNAME\$user"
if($drive -notmatch '^[A-Z]:$'){throw 'Выберите локальный диск.'}
$path="$drive\HomeDiscPhotos"
$profile=Get-NetConnectionProfile | Where-Object NetworkCategory -eq Private
$ips=@(foreach($p in $profile){
 Get-NetIPAddress -InterfaceIndex $p.InterfaceIndex -AddressFamily IPv4 -AddressState Preferred | Where-Object IPAddress -Match '^(192\.168\.|10\.|172\.(1[6-9]|2[0-9]|3[01])\.)' | Select-Object -ExpandProperty IPAddress
})
$shares=@(Get-SmbShare)
$share=$shares | Where-Object Name -eq Photos
$existing=Get-LocalUser | Where-Object Name -eq $user
$roots=@($shares | Where-Object { !$_.Special -and $_.Path -match '^[A-Z]:\\?$' })
if($mode -eq 'check'){
 return ('{0}|{1}|{2}|{3}' -f [int][bool]$existing, $share.Path, ($ips -join ', '), ($roots.Name -join ', '))
}
if($mode -ne 'apply' -or $null -eq $secret -or $secret.Length -eq 0){throw 'Нужен пароль.'}
if(!$ips.Count){throw 'Нет домашней сети. В параметрах Windows выберите профиль «Частная» только для доверенной домашней сети.'}
if([bool]$existing -ne $known){throw 'Список пользователей изменился. Откройте мастер заново.'}
if($share -and ($share.Path -ne $path)){throw "Имя Photos уже занято папкой $($share.Path). Мастер её не изменит."}
if((Get-Service LanmanServer).Status -ne 'Running'){throw 'Запустите службу Windows «Сервер» и повторите.'}
if(!(Get-SmbServerConfiguration).EnableSMB2Protocol){throw 'На ПК отключён SMB 2/3. Обратитесь к администратору.'}
if([IO.DriveInfo]::new($drive).DriveFormat -ne 'NTFS'){throw 'Выберите локальный диск NTFS.'}
foreach($dir in @($path,"$path\Фото","$path\Видео")){
 if(Test-Path -LiteralPath $dir){
   $item=Get-Item -LiteralPath $dir -Force
   if(!$item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)){throw "Нужна обычная папка. Проверьте $dir."}
 }
}
if($existing){
 if(!$existing.Enabled){throw 'Учетная запись photoapp отключена. Мастер не будет её включать.'}
 if(Get-LocalGroupMember -SID 'S-1-5-32-544' | Where-Object SID -eq $existing.SID){throw 'photoapp входит в группу администраторов. Для Home Disc нужна обычная учётная запись.'}
 if(![DiscSetup]::ValidateLocal($secret)){throw 'Windows не подтвердила вход photoapp. Введите текущий пароль этой учётной записи. PIN не подходит.'}
}else{
 if($secret.Length -lt 12){throw 'Для нового пользователя нужен пароль от 12 символов.'}
 if($roots.Count){throw 'На ПК открыт общий доступ ко всему диску. Ограничьте его в Windows перед созданием новой учётной записи.'}
}
$created=$false
try {
 if(!$existing){
   $existing=New-LocalUser -Name $user -Password $secret -Description 'Home Disc' -Disabled
   $created=$true
 }
 foreach($dir in @($path,"$path\Фото","$path\Видео")){
   if(!(Test-Path -LiteralPath $dir)){New-Item -ItemType Directory -Path $dir | Out-Null}
 }
 $acl=Get-Acl -LiteralPath $path
 $rule=New-Object System.Security.AccessControl.FileSystemAccessRule($existing.SID,'Modify','ContainerInherit,ObjectInherit','None','Allow')
 $acl.AddAccessRule($rule)
 Set-Acl -LiteralPath $path -AclObject $acl
 if(!$share){
  New-SmbShare -Name Photos -Path $path -ChangeAccess $account -FullAccess ([Security.Principal.WindowsIdentity]::GetCurrent().Name) -CachingMode None | Out-Null
 }else{
  $rights=Get-SmbShareAccess -Name Photos | Where-Object AccountName -eq $account
  if($rights | Where-Object AccessControlType -eq Deny){throw 'Для photoapp задан явный запрет на Photos. Проверьте разрешения Windows.'}
  if(!($rights | Where-Object AccessRight -in 'Change','Full')){Grant-SmbShareAccess -Name Photos -AccountName $account -AccessRight Change -Force | Out-Null}
 }
 if($allowFirewall -and !(Get-NetFirewallRule -Name 'HomeDiscLocal445' -ErrorAction SilentlyContinue)){
   New-NetFirewallRule -Name 'HomeDiscLocal445' -DisplayName 'Home Disc SMB (Private LAN)' -Direction Inbound -Protocol TCP -LocalPort 445 -Profile Private -RemoteAddress LocalSubnet -Action Allow | Out-Null
 }
 if($created){Enable-LocalUser -SID $existing.SID}
 return ($ips -join ', ')
}catch{
 if($created){Remove-LocalUser -SID $existing.SID -ErrorAction SilentlyContinue}
 throw
}
