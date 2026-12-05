// Smart Channel Setup: installs the Windows app for the current user (no admin rights needed).
// build.ps1 compiles this together with SmartChannel.cs (for the logo, colours and install paths) and packs the
// finished "Smart Channel.exe" inside it as a resource.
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
            if (args.Contains("--quiet")) { Installer.Install(); return; }            // for scripts: install without asking
            try { SetProcessDPIAware(); } catch { }
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            if (args.Length >= 2 && args[0] == "--snapshot") { SetupForm.Snapshot(args[1], args.Length > 2 ? args[2] : "start"); return; }
            Application.Run(new SetupForm());
        }
    }

    /// <summary>Copies the app into the user's Programs folder, adds Desktop and Start menu shortcuts, and an entry in
    /// Settings > Apps so it can be removed like any other program.</summary>
    static class Installer
    {
        public static bool Installed { get { return File.Exists(InstallPaths.Exe); } }

        public static void Install()
        {
            Directory.CreateDirectory(InstallPaths.Folder);
            foreach (var p in Process.GetProcessesByName("Smart Channel")) try { p.Kill(); p.WaitForExit(3000); } catch { }   // an old copy still starting up
            using (var res = Assembly.GetExecutingAssembly().GetManifestResourceStream("SmartChannel.exe"))
            using (var f = new FileStream(InstallPaths.Exe, FileMode.Create)) res.CopyTo(f);
            Shortcut(InstallPaths.DesktopLink);
            Shortcut(InstallPaths.MenuLink);
            string version = FileVersionInfo.GetVersionInfo(InstallPaths.Exe).FileVersion ?? "1.0";
            using (var k = Registry.CurrentUser.CreateSubKey(InstallPaths.UninstallKey))
            {
                k.SetValue("DisplayName", "Smart Channel");
                k.SetValue("DisplayIcon", InstallPaths.Exe + ",0");
                k.SetValue("DisplayVersion", version);
                k.SetValue("Publisher", "Smart Channel");
                k.SetValue("InstallLocation", InstallPaths.Folder);
                k.SetValue("UninstallString", "\"" + InstallPaths.Exe + "\" --uninstall");
                k.SetValue("QuietUninstallString", "\"" + InstallPaths.Exe + "\" --uninstall --quiet");
                k.SetValue("NoModify", 1, RegistryValueKind.DWord);
                k.SetValue("NoRepair", 1, RegistryValueKind.DWord);
                k.SetValue("EstimatedSize", (int)(new FileInfo(InstallPaths.Exe).Length / 1024) + 1, RegistryValueKind.DWord);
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
                st.InvokeMember("TargetPath", BindingFlags.SetProperty, null, sc, new object[] { InstallPaths.Exe });
                st.InvokeMember("WorkingDirectory", BindingFlags.SetProperty, null, sc, new object[] { InstallPaths.Folder });
                st.InvokeMember("IconLocation", BindingFlags.SetProperty, null, sc, new object[] { InstallPaths.Exe + ",0" });
                st.InvokeMember("Description", BindingFlags.SetProperty, null, sc, new object[] { "Smart Channel" });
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
            Text = "Smart Channel Setup";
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
                message = Installer.Installed
                    ? "Smart Channel is already on this PC. Update it to this version?"
                    : "Puts Smart Channel on this PC, with shortcuts on the desktop and in the Start menu. It finds your TV box on the home Wi-Fi by itself.";
                secondary.Text = "Cancel"; primary.Text = Installer.Installed ? "Update" : "Install";
            }
            else if (state == "done")
            {
                message = "Done. Smart Channel is on your desktop and in the Start menu. To remove it later, use Settings > Apps.";
                secondary.Text = "Close"; primary.Text = "Open Smart Channel";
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
                try { Process.Start(new ProcessStartInfo(InstallPaths.Exe) { WorkingDirectory = InstallPaths.Folder }); } catch { }
                Close();
                return;
            }
            try { Cursor = Cursors.WaitCursor; Installer.Install(); Show("done", null); }
            catch (Exception ex) { Show("failed", ex.Message); }
            finally { Cursor = Cursors.Default; }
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
                g.DrawString(state == "start" && Installer.Installed ? "Update Smart Channel" : state == "done" ? "Installed" : "Install Smart Channel", f, b, new RectangleF(0, 98, W, 36), fmt);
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
}
