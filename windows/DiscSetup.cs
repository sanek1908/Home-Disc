using System;
using System.Drawing;
using System.IO;
using System.Reflection;
using System.Security;
using System.Management.Automation;
using System.Runtime.InteropServices;
using System.Windows.Forms;
using System.Threading.Tasks;
public class DiscSetup : Form {
 [DllImport("advapi32.dll",CharSet=CharSet.Unicode,SetLastError=true)]
 static extern bool LogonUser(string name,string machine,IntPtr password,int type,int provider,out IntPtr token);
 [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr handle);
 public static bool ValidateLocal(SecureString password){
  IntPtr p=Marshal.SecureStringToGlobalAllocUnicode(password), t;
  try {if(!LogonUser("photoapp",Environment.MachineName,p,3,0,out t))return false;CloseHandle(t);return true;}
  finally {Marshal.ZeroFreeGlobalAllocUnicode(p);}
 }
 static string Run(string drive,string mode,bool known,SecureString secret,bool fw){
  using(var rd=new StreamReader(Assembly.GetExecutingAssembly().GetManifestResourceStream("setup.ps1")))
  using(var ps=PowerShell.Create()){
   ps.AddScript(rd.ReadToEnd()).AddParameter("drive",drive).AddParameter("mode",mode).AddParameter("known",known).AddParameter("secret",secret).AddParameter("allowFirewall",fw);
   var rows=ps.Invoke();
   if(ps.HadErrors)throw new Exception(ps.Streams.Error[0].Exception.Message);
   if(rows.Count!=1)throw new Exception("Не удалось прочитать параметры Windows.");
   return rows[0].ToString();
  }
 }
 [STAThread] public static int Main(string[] args){
  Environment.SetEnvironmentVariable("PSModulePath",Path.Combine(Environment.SystemDirectory,@"WindowsPowerShell\v1.0\Modules"));
  if(args.Length==1 && args[0]=="--check"){
   try{Console.WriteLine(Run("G:","check",false,null,false));return 0;}catch(Exception e){Console.Error.WriteLine(e.Message);return 1;}
  }
  Application.EnableVisualStyles();Application.Run(new DiscSetup());return 0;
 }
 ComboBox disk=new ComboBox();
 TextBox first=new TextBox(),second=new TextBox();
 CheckBox firewall=new CheckBox();
 Button go=new Button();
 Label state,what,repeat,warning;
 bool known,busy,done,loaded;
 Color teal=Color.FromArgb(8,105,94);
 T Put<T>(T c,int x,int y,int w,int h,string txt) where T:Control{
  c.SetBounds(x,y,w,h);c.Text=txt;Controls.Add(c);return c;
 }
 Label LabelAt(int y,int h,string s){return Put(new Label(),26,y,508,h,s);}
 public DiscSetup(){
  Text="Home Disc   •   Настройка ПК"; Font=new Font("Segoe UI",10);BackColor=Color.White;ForeColor=Color.FromArgb(19,46,54);
  AutoScaleMode=AutoScaleMode.Font;StartPosition=FormStartPosition.CenterScreen;FormBorderStyle=FormBorderStyle.FixedDialog;MaximizeBox=false;ClientSize=new Size(560,586);
  var title=LabelAt(18,44,"Home Disc");title.Font=new Font(Font.FontFamily,20,FontStyle.Bold);title.ForeColor=teal;
  state=LabelAt(69,54,"Проверяю папку, пользователя и домашнюю сеть…");
  Put(new Label(),26,130,140,26,"Диск для фото");
  Put(disk,175,126,100,30,"");disk.DropDownStyle=ComboBoxStyle.DropDownList;
  Put(new Label(),287,130,245,30,@"\HomeDiscPhotos   →   Photos");
  what=LabelAt(174,30,"Пароль");
  Put(first,26,204,508,32,"");first.UseSystemPasswordChar=true;first.MaxLength=127;
  repeat=LabelAt(245,28,"Повторите пароль");Put(second,26,273,508,32,"");second.UseSystemPasswordChar=true;second.MaxLength=127;
  Put(firewall,26,317,508,52,"Разрешить SMB в брандмауэре для локальной подсети частной сети (TCP 445, для всех общих папок)");
  warning=LabelAt(385,123,"");warning.ForeColor=Color.FromArgb(125,69,13);
  Put(go,26,516,508,48,"Настроить");go.FlatStyle=FlatStyle.Flat;go.BackColor=teal;go.ForeColor=Color.White;go.Enabled=false;
  AcceptButton=go;go.Click+=async delegate{await Apply();};Shown+=async delegate{await Inspect();};
  FormClosing+=delegate(object sender,FormClosingEventArgs e){if(busy)e.Cancel=true;};
 }
 async Task Inspect(){
  busy=true;
  try{
   disk.Items.Clear();
   foreach(var d in DriveInfo.GetDrives())if(d.DriveType==DriveType.Fixed && d.IsReady && d.DriveFormat=="NTFS")disk.Items.Add(d.Name.Substring(0,2));
   if(disk.Items.Count==0)throw new Exception("Не найден локальный диск NTFS.");
   var data=(await Task.Run(()=>Run("G:","check",false,null,false))).Split('|');
   known=data[0]=="1";
   string selected=data[1].Length>=2?data[1].Substring(0,2):"G:";
   disk.SelectedIndex=Math.Max(0,disk.Items.IndexOf(selected));disk.Enabled=data[1]=="";
   if(data[1]!="" && !String.Equals(data[1],disk.Text+@"\HomeDiscPhotos",StringComparison.OrdinalIgnoreCase))throw new Exception("Ресурс Photos занят другой папкой: "+data[1]);
   state.Text=known?"Пользователь photoapp уже есть. Его пароль сохранится.":"Будет создан пользователь photoapp без прав администратора.";
   state.Text+="\r\nПапки «Фото» и «Видео» будут доступны для записи.";
   what.Text=known?"Текущий пароль Windows для photoapp":"Придумайте пароль для photoapp (от 12 символов)";
   second.Visible=repeat.Visible=!known;
   if(known)repeat.Visible=true;
   if(known)repeat.Text="Введите пароль этой учётной записи, а не PIN компьютера.";
   warning.Text=data[3]==""?"Приложение на телефоне должно быть в той же домашней сети.":("В Windows открыт общий доступ ко всему диску ("+data[3]+"). Мастер не изменит его. Проверьте права отдельно.");
   if(data[2]=="")throw new Exception("Нет частной сети с локальным IPv4. Проверьте профиль домашней сети в Windows.");
   go.Text=known?"Проверить пароль и настроить":"Создать пользователя и настроить";loaded=true;first.Focus();
  }catch(Exception e){state.Text="Настройка приостановлена";warning.Text=e.Message;go.Text="Проверить ещё раз";}
  finally{busy=false;go.Enabled=true;}
 }
 async Task Apply(){
  if(done){Close();return;}
  if(!loaded){await Inspect();return;}
  if(first.TextLength==0 || (!known && (first.TextLength<12 || first.Text!=second.Text))){MessageBox.Show(this,known?"Введите пароль photoapp.":"Пароли должны совпадать и содержать не менее 12 символов.");return;}
  string d=disk.Text;bool fw=firewall.Checked;
  if(MessageBox.Show(this,@"Папка: "+d+@"\HomeDiscPhotos"+"\r\nОбщий доступ: Photos\r\n"+(known?"Проверить текущий пароль photoapp.":"Создать пользователя photoapp.")+"\r\nВыдать photoapp права на изменение файлов в этой папке."+(fw?"\r\nОткрыть SMB для локальной подсети частной сети.":""),"Применить изменения?",MessageBoxButtons.OKCancel,MessageBoxIcon.Information)!=DialogResult.OK)return;
  busy=true;go.Enabled=first.Enabled=second.Enabled=disk.Enabled=firewall.Enabled=false;go.Text="Настраиваю…";
  try{
   using(var password=new SecureString()){
    foreach(char c in first.Text)password.AppendChar(c);password.MakeReadOnly();first.Clear();second.Clear();
    string ip=await Task.Run(()=>Run(d,"apply",known,password,fw));
    done=true;
    foreach(Control c in Controls)if(c!=go && c.Top>60)c.Visible=false;
    var heading=LabelAt(85,45,"Готово. Данные для телефона");heading.Font=new Font(Font.FontFamily,15,FontStyle.Bold);
    Put(new TextBox{Multiline=true,ReadOnly=true,BorderStyle=BorderStyle.None,BackColor=Color.White},26,148,508,172,
     "Адрес ПК     "+ip+"\r\n\r\nОбщая папка     Photos\r\n\r\nПользователь     photoapp\r\n\r\nИмя ПК или домен     "+Environment.MachineName);
    LabelAt(334,165,"Откройте Home Disc на телефоне. Нажмите на карандаш и сверьте параметры. Введите тот же пароль и нажмите «Подключить».\r\n\r\nДля проверки отправьте один снимок. Копии появятся в "+d+@"\HomeDiscPhotos.");
   }
  }catch(Exception e){MessageBox.Show(this,e.Message,"Не удалось завершить настройку",MessageBoxButtons.OK,MessageBoxIcon.Warning);loaded=false;}
  finally{busy=false;go.Enabled=true;go.Text=done?"Закрыть":"Проверить ещё раз";if(!done){first.Enabled=second.Enabled=firewall.Enabled=true;}} 
  if(!done)await Inspect();
 }
}

