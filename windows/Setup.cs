// Smart Channel Setup: installs a Windows app for the current user (no admin rights needed).
// build.ps1 compiles this together with SmartChannel.cs (for the logo, colours and install paths) and packs the
// finished "Smart Channel.exe" (the remote for the TV box) inside it as a resource.
// build-player.ps1 compiles it with PLAYER defined instead: "Smart Channel Player Setup.exe", which carries the computer
// player (a folder with its own Java) as player.zip, and a small copy of itself without the player (uninstall.exe) that
// it leaves in the player's folder for Settings > Apps to run.
using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Drawing.Text;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Windows.Forms;
using Microsoft.Win32;

namespace SmartChannel
{
    static class SetupProgram
    {
        [DllImport("user32.dll")] static extern bool SetProcessDPIAware();

        [STAThread]
        static void Main(string[] args)
        {
#if PLAYER
            // run by Settings > Apps > Smart Channel Player > Uninstall: Uninstall.exe is this program without the player inside
            bool carriesPlayer = Assembly.GetExecutingAssembly().GetManifestResourceInfo("player.zip") != null;
            if ((args.Length >= 1 && args[0] == "--uninstall") || !carriesPlayer)
            {
                Application.EnableVisualStyles();
                PlayerUninstaller.Run(args.Contains("--quiet"));
                return;
            }
#endif
            if (args.Contains("--quiet")) { Installer.Install(); return; }            // for scripts: install without asking
            try { SetProcessDPIAware(); } catch { }
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            if (args.Length >= 2 && args[0] == "--snapshot") { SetupForm.Snapshot(args[1], args.Length > 2 ? args[2] : "start"); return; }
            Application.Run(new SetupForm());
        }
    }

    /// <summary>What this installer puts on the PC.</summary>
    static class Product
    {
#if PLAYER
        public const string Name = "Smart Channel Player";
        public const string OpenLabel = "Start watching";
        public const string Blurb = "Puts Smart Channel Player on this PC: the smart channel itself, playing in its own window. Shortcuts go on the desktop and in the Start menu.";
        public static string Folder { get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", Name); } }
        public static string Exe { get { return Path.Combine(Folder, Name + ".exe"); } }
        public static string Uninstaller { get { return Path.Combine(Folder, "Uninstall.exe"); } }
        /// <summary>Where the player keeps the TV service details, guide and viewing history.</summary>
        public static string Data { get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), Name); } }
        public const string Key = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\SmartChannelPlayer";
#else
        public const string Name = "Smart Channel";
        public const string OpenLabel = "Open Smart Channel";
        public const string Blurb = "Puts Smart Channel on this PC, with shortcuts on the desktop and in the Start menu. It finds your TV box on the home Wi-Fi by itself.";
        public static string Folder { get { return InstallPaths.Folder; } }
        public static string Exe { get { return InstallPaths.Exe; } }
        public static string Uninstaller { get { return InstallPaths.Exe; } }
        public const string Key = InstallPaths.UninstallKey;
#endif
        public static string DesktopLink { get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), Name + ".lnk"); } }
        public static string MenuLink { get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), Name + ".lnk"); } }

        /// <summary>Closes a running copy, so its files can be replaced or removed.</summary>
        public static void Stop()
        {
#if PLAYER
            // ask the player to quit by itself first, so its window closes with it
            if (Process.GetProcessesByName(Name).Length > 0)
                try
                {
                    int port = int.Parse(File.ReadAllText(Path.Combine(Data, "port")).Trim());
                    var req = (System.Net.HttpWebRequest)System.Net.WebRequest.Create("http://127.0.0.1:" + port + "/api/player_event");
                    req.Method = "POST"; req.ContentType = "application/json"; req.Timeout = 3000;
                    byte[] body = System.Text.Encoding.UTF8.GetBytes("{\"event\":\"quit\"}");
                    using (var s = req.GetRequestStream()) s.Write(body, 0, body.Length);
                    req.GetResponse().Close();
                    for (int i = 0; i < 20 && Process.GetProcessesByName(Name).Length > 0; i++) System.Threading.Thread.Sleep(250);
                }
                catch { }
#endif
            foreach (var p in Process.GetProcessesByName(Name)) try { p.Kill(); p.WaitForExit(3000); } catch { }
        }
    }

    /// <summary>Copies the app into the user's Programs folder, adds Desktop and Start menu shortcuts, and an entry in
    /// Settings > Apps so it can be removed like any other program.</summary>
    static class Installer
    {
        public static bool Installed { get { return File.Exists(Product.Exe); } }

        public static void Install()
        {
            Product.Stop();                                  // an old copy still running
#if PLAYER
            // the player is a folder (with its own Java inside): unpack the new one beside the old, then swap them over
            string fresh = Product.Folder + ".new";
            if (Directory.Exists(fresh)) Directory.Delete(fresh, true);
            using (var res = Assembly.GetExecutingAssembly().GetManifestResourceStream("player.zip"))
            using (var zip = new System.IO.Compression.ZipArchive(res)) System.IO.Compression.ZipFileExtensions.ExtractToDirectory(zip, fresh);
            for (int i = 0; Directory.Exists(Product.Folder); i++)
                try { Directory.Delete(Product.Folder, true); }
                catch (IOException) { if (i >= 10) throw; System.Threading.Thread.Sleep(500); }
            Directory.Move(fresh, Product.Folder);
            using (var res = Assembly.GetExecutingAssembly().GetManifestResourceStream("uninstall.exe"))
            using (var f = new FileStream(Product.Uninstaller, FileMode.Create)) res.CopyTo(f);
            long size = new DirectoryInfo(Product.Folder).EnumerateFiles("*", SearchOption.AllDirectories).Sum(f => f.Length);
#else
            Directory.CreateDirectory(Product.Folder);
            using (var res = Assembly.GetExecutingAssembly().GetManifestResourceStream("SmartChannel.exe"))
            using (var f = new FileStream(Product.Exe, FileMode.Create)) res.CopyTo(f);
            long size = new FileInfo(Product.Exe).Length;
#endif
            Shortcut(Product.DesktopLink);
            Shortcut(Product.MenuLink);
            string version = FileVersionInfo.GetVersionInfo(Product.Exe).FileVersion ?? "1.0";
            using (var k = Registry.CurrentUser.CreateSubKey(Product.Key))
            {
                k.SetValue("DisplayName", Product.Name);
                k.SetValue("DisplayIcon", Product.Exe + ",0");
                k.SetValue("DisplayVersion", version);
                k.SetValue("Publisher", "Smart Channel");
                k.SetValue("InstallLocation", Product.Folder);
                k.SetValue("UninstallString", "\"" + Product.Uninstaller + "\" --uninstall");
                k.SetValue("QuietUninstallString", "\"" + Product.Uninstaller + "\" --uninstall --quiet");
                k.SetValue("NoModify", 1, RegistryValueKind.DWord);
                k.SetValue("NoRepair", 1, RegistryValueKind.DWord);
                k.SetValue("EstimatedSize", (int)(size / 1024) + 1, RegistryValueKind.DWord);
            }
        }

        /// <summary>A shortcut to the app, made with Windows' own shortcut maker (late-bound, so no extra references).</summary>
        static void Shortcut(string lnk)
        {
            var t = Type.GetTypeFromProgID("WScript.Shell");
            object shell = Activator.CreateInstance(t);
            try
            {
                object sc = t.InvokeMember("CreateShortcut", BindingFlags.InvokeMethod, null, shell, new object[] { lnk });
                var st = sc.GetType();
                st.InvokeMember("TargetPath", BindingFlags.SetProperty, null, sc, new object[] { Product.Exe });
                st.InvokeMember("WorkingDirectory", BindingFlags.SetProperty, null, sc, new object[] { Product.Folder });
                st.InvokeMember("IconLocation", BindingFlags.SetProperty, null, sc, new object[] { Product.Exe + ",0" });
                st.InvokeMember("Description", BindingFlags.SetProperty, null, sc, new object[] { Product.Name });
                st.InvokeMember("Save", BindingFlags.InvokeMethod, null, sc, null);
                Marshal.FinalReleaseComObject(sc);
            }
            finally { Marshal.FinalReleaseComObject(shell); }
        }
    }

    /// <summary>The installer window: the logo, one sentence, and two buttons.</summary>
    class SetupForm : Form
    {
        const float W = 480, H = 300;
        [DllImport("user32.dll")] static extern bool ReleaseCapture();
        [DllImport("user32.dll")] static extern IntPtr SendMessage(IntPtr h, int msg, IntPtr w, IntPtr l);
        [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr h, int attr, ref int value, int size);

        readonly float k;
        readonly Palette pal = Palette.For(Box.Theme());
        readonly Button secondary = new Button(), primary = new Button();
        readonly RectangleF closeBox = new RectangleF(W - 38, 4, 34, 34);
        string state = "start";      // start, done, failed
        string message = "";

        public SetupForm()
        {
            using (var g = Graphics.FromHwnd(IntPtr.Zero)) k = g.DpiX / 96f;
            Text = Product.Name + " Setup";
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.CenterScreen;
            AutoScaleMode = AutoScaleMode.None;
            ClientSize = new Size(S(W), S(H));
            DoubleBuffered = true;
            BackColor = pal.Back;
            KeyPreview = true;
            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }
            Style(secondary, pal.Surface, pal.Text, new RectangleF(98, 234, 110, 36));
            Style(primary, pal.Gold, pal.Ink, new RectangleF(218, 234, 164, 36));
            secondary.Click += (s, e) => Close();
            primary.Click += (s, e) => Primary();
            Controls.AddRange(new Control[] { secondary, primary });
            Show("start", null);
        }

        int S(float v) { return (int)Math.Round(v * k); }

        void Style(Button b, Color back, Color fore, RectangleF r)
        {
            b.FlatStyle = FlatStyle.Flat; b.FlatAppearance.BorderSize = 0;
            b.FlatAppearance.MouseOverBackColor = ControlPaint.Light(back, 0.25f);
            b.BackColor = back; b.ForeColor = fore; b.UseVisualStyleBackColor = false;
            b.Font = new Font("Segoe UI Semibold", 10.5f); b.Cursor = Cursors.Hand;
            b.Bounds = new Rectangle(S(r.X), S(r.Y), S(r.Width), S(r.Height));
        }

        void Show(string newState, string error)
        {
            state = newState;
            if (state == "start")
            {
                message = Installer.Installed ? Product.Name + " is already on this PC. Update it to this version?" : Product.Blurb;
                secondary.Text = "Cancel"; primary.Text = Installer.Installed ? "Update" : "Install";
            }
            else if (state == "done")
            {
                message = "Done. " + Product.Name + " is on your desktop and in the Start menu. To remove it later, use Settings > Apps.";
                secondary.Text = "Close"; primary.Text = Product.OpenLabel;
            }
            else
            {
                message = "Couldn't install: " + error;
                secondary.Text = "Close"; primary.Text = "Try again";
            }
            Invalidate();
        }

        void Primary()
        {
            if (state == "done")
            {
                try { Process.Start(new ProcessStartInfo(Product.Exe) { WorkingDirectory = Product.Folder }); } catch { }
                Close();
                return;
            }
            try { Cursor = Cursors.WaitCursor; primary.Enabled = false; Refresh(); Installer.Install(); Show("done", null); }
            catch (Exception ex) { Show("failed", ex.Message); }
            finally { Cursor = Cursors.Default; primary.Enabled = true; }
        }

        protected override CreateParams CreateParams
        {
            get { var cp = base.CreateParams; cp.ClassStyle |= 0x20000; return cp; }   // drop shadow
        }

        protected override void OnHandleCreated(EventArgs e)
        {
            base.OnHandleCreated(e);
            try { int round = 2; DwmSetWindowAttribute(Handle, 33, ref round, 4); } catch { }
        }

        protected override void OnKeyDown(KeyEventArgs e) { if (e.KeyCode == Keys.Escape) Close(); base.OnKeyDown(e); }

        protected override void OnMouseMove(MouseEventArgs e)
        {
            base.OnMouseMove(e);
            Cursor = closeBox.Contains(e.X / k, e.Y / k) ? Cursors.Hand : Cursors.Default;
        }

        protected override void OnMouseDown(MouseEventArgs e)
        {
            base.OnMouseDown(e);
            if (e.Button != MouseButtons.Left) return;
            if (closeBox.Contains(e.X / k, e.Y / k)) { Close(); return; }
            ReleaseCapture(); SendMessage(Handle, 0xA1, (IntPtr)2, IntPtr.Zero);
        }

        protected override void OnPaintBackground(PaintEventArgs e) { }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;
            g.TextRenderingHint = TextRenderingHint.AntiAliasGridFit;
            g.ScaleTransform(k, k);
            using (var b = new SolidBrush(pal.Back)) g.FillRectangle(b, 0, 0, W, H);
            Art.Logo(g, (W - 56) / 2, 30, 56, pal.Gold, 1);
            using (var f = new Font("Segoe UI Semibold", 24f, FontStyle.Regular, GraphicsUnit.Pixel))
            using (var fmt = new StringFormat { Alignment = StringAlignment.Center })
            using (var b = new SolidBrush(pal.Text))
                g.DrawString(state == "start" && Installer.Installed ? "Update " + Product.Name : state == "done" ? "Installed" : "Install " + Product.Name, f, b, new RectangleF(0, 98, W, 36), fmt);
            using (var f = new Font("Segoe UI", 14f, FontStyle.Regular, GraphicsUnit.Pixel))
            using (var fmt = new StringFormat { Alignment = StringAlignment.Center, LineAlignment = StringAlignment.Center })
            using (var b = new SolidBrush(state == "failed" ? Color.FromArgb(224, 98, 90) : pal.Muted))
                g.DrawString(message, f, b, new RectangleF(44, 138, W - 88, 82), fmt);
            using (var pen = new Pen(pal.Muted, 1.4f))
            { g.DrawLine(pen, W - 27, 15, W - 15, 27); g.DrawLine(pen, W - 15, 15, W - 27, 27); }
        }

        /// <summary>Saves a picture of the window (for checking the design): state "start" or "done".</summary>
        public static void Snapshot(string file, string state)
        {
            using (var f = new SetupForm())
            {
                f.ShowInTaskbar = false; f.StartPosition = FormStartPosition.Manual; f.Location = new Point(-10000, -10000);
                f.Show();
                if (state == "done") f.Show("done", null);
                Application.DoEvents();
                using (var bmp = new Bitmap(f.ClientSize.Width, f.ClientSize.Height))
                {
                    f.DrawToBitmap(bmp, new Rectangle(Point.Empty, f.ClientSize));
                    bmp.Save(file, ImageFormat.Png);
                }
                f.Close();
            }
        }
    }

#if PLAYER
    /// <summary>Removes the player: its shortcuts, the Apps-list entry and its folder, and (if you say so) your details and history.</summary>
    static class PlayerUninstaller
    {
        public static void Run(bool quiet)
        {
            if (!quiet && MessageBox.Show("Remove Smart Channel Player from this PC?", Product.Name, MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) return;
            bool data = !quiet && MessageBox.Show("Also delete your TV service details, settings and viewing history from this PC?\n\nChoose No to keep them for next time.",
                Product.Name, MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes;
            Product.Stop();
            foreach (var lnk in new[] { Product.DesktopLink, Product.MenuLink })
                try { if (File.Exists(lnk)) File.Delete(lnk); } catch { }
            try { Registry.CurrentUser.DeleteSubKeyTree(Product.Key, false); } catch { }
            if (data) try { if (Directory.Exists(Product.Data)) Directory.Delete(Product.Data, true); } catch { }
            // this program is inside the folder being removed: a hidden command removes it a moment after this exits
            try
            {
                Process.Start(new ProcessStartInfo("cmd.exe", "/c ping 127.0.0.1 -n 3 > nul & rmdir /s /q \"" + Product.Folder + "\"")
                    { CreateNoWindow = true, UseShellExecute = false, WindowStyle = ProcessWindowStyle.Hidden });
            }
            catch { }
            if (!quiet) MessageBox.Show("Smart Channel Player has been removed from this PC.", Product.Name, MessageBoxButtons.OK, MessageBoxIcon.Information);
        }
    }
#endif
}
