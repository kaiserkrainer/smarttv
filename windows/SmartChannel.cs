// Smart Channel for Windows: finds the Smart Channel box on the home Wi-Fi and opens its tablet app in its own window.
// Build it with build.ps1, which uses the C# compiler that comes with Windows (nothing to download).
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Drawing.Text;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;

[assembly: System.Reflection.AssemblyTitle("Smart Channel")]
[assembly: System.Reflection.AssemblyProduct("Smart Channel")]
[assembly: System.Reflection.AssemblyDescription("Smart Channel")]
[assembly: System.Reflection.AssemblyVersion("1.0.0.0")]
[assembly: System.Reflection.AssemblyFileVersion("1.0.0.0")]

namespace SmartChannel
{
    static class Program
    {
        [DllImport("user32.dll")] static extern bool SetProcessDPIAware();

        [STAThread]
        static void Main(string[] args)
        {
            // used by build.ps1: draw the icon (and the page's favicon) from the same artwork as the splash screen
            if (args.Length == 3 && args[0] == "--make-icon") { Art.WriteIcon(args[1]); File.WriteAllBytes(args[2], Art.Png(64)); return; }
            try { SetProcessDPIAware(); } catch { }
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            if (args.Length >= 2 && args[0] == "--snapshot") { Splash.Snapshot(args[1], args.Length > 2 ? args[2] : null); return; }
            string box = null;
            for (int i = 0; i + 1 < args.Length; i++) if (args[i] == "--box") box = args[i + 1];
            Application.Run(new Splash(box));
        }
    }

    /// <summary>Finding the box: the last address that worked, otherwise every address on the local network.</summary>
    static class Box
    {
        public const int Port = 8765;

        static string SaveFile
        {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Smart Channel", "box.txt"); }
        }

        public static string Saved()
        {
            try { return File.Exists(SaveFile) ? File.ReadAllText(SaveFile).Trim() : null; } catch { return null; }
        }

        public static void Save(string host)
        {
            try { Directory.CreateDirectory(Path.GetDirectoryName(SaveFile)); File.WriteAllText(SaveFile, host); } catch { }
        }

        /// <summary>"http://192.168.1.50:8765/" or "192.168.1.50" both become "192.168.1.50".</summary>
        public static string Clean(string s)
        {
            if (s == null) return "";
            s = s.Trim();
            int i = s.IndexOf("://", StringComparison.Ordinal); if (i >= 0) s = s.Substring(i + 3);
            i = s.IndexOf('/'); if (i >= 0) s = s.Substring(0, i);
            i = s.IndexOf(':'); if (i >= 0) s = s.Substring(0, i);
            return s;
        }

        /// <summary>True if a Smart Channel box answers at this address.</summary>
        public static bool IsBox(string host, int timeoutMs)
        {
            try
            {
                var req = (HttpWebRequest)WebRequest.Create("http://" + host + ":" + Port + "/api/state");
                req.Timeout = timeoutMs; req.ReadWriteTimeout = timeoutMs; req.Proxy = null;
                using (var resp = (HttpWebResponse)req.GetResponse())
                using (var r = new StreamReader(resp.GetResponseStream(), Encoding.UTF8))
                    return r.ReadToEnd().Contains("\"picks\"");
            }
            catch { return false; }
        }

        /// <summary>Every other address on the networks this PC is connected to.</summary>
        public static List<string> Neighbours()
        {
            var hosts = new List<string>();
            var seen = new HashSet<string>();
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback || ni.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    var b = ua.Address.GetAddressBytes();
                    if (b[0] == 169 && b[1] == 254) continue;
                    string prefix = b[0] + "." + b[1] + "." + b[2] + ".";
                    if (!seen.Add(prefix)) continue;
                    for (int h = 1; h < 255; h++) if (h != b[3]) hosts.Add(prefix + h);
                }
            }
            return hosts;
        }

        /// <summary>Knocks on every address at once; the first one that turns out to be the box wins.</summary>
        public static Task<string> Find(List<string> hosts)
        {
            var done = new TaskCompletionSource<string>();
            int left = hosts.Count;
            if (left == 0) { done.SetResult(null); return done.Task; }
            foreach (var h in hosts)
                Probe(h).ContinueWith(t =>
                {
                    if (t.Status == TaskStatus.RanToCompletion && t.Result != null) done.TrySetResult(t.Result);
                    if (System.Threading.Interlocked.Decrement(ref left) == 0) done.TrySetResult(null);
                });
            return done.Task;
        }

        static async Task<string> Probe(string host)
        {
            using (var c = new TcpClient())
            {
                Task conn;
                try { conn = c.ConnectAsync(host, Port); } catch { return null; }
                var first = await Task.WhenAny(conn, Task.Delay(900)).ConfigureAwait(false);
                if (first != conn || conn.IsFaulted || conn.IsCanceled)
                {
                    var observed = conn.ContinueWith(t => { var unused = t.Exception; });
                    return null;
                }
            }
            bool ok = await Task.Run(() => IsBox(host, 3000)).ConfigureAwait(false);
            return ok ? host : null;
        }
    }

    /// <summary>The little 80s splash window shown while the box is found, and where to type its address if it can't be.</summary>
    class Splash : Form
    {
        const float W = 480, H = 300, Horizon = 196;
        static readonly Color Ink = Color.FromArgb(18, 5, 43);

        [DllImport("user32.dll")] static extern bool ReleaseCapture();
        [DllImport("user32.dll")] static extern IntPtr SendMessage(IntPtr h, int msg, IntPtr w, IntPtr l);
        [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr SendMessage(IntPtr h, int msg, IntPtr w, string l);
        [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr h, int attr, ref int value, int size);

        readonly float k;
        readonly string forced;
        readonly Timer anim = new Timer { Interval = 33 };
        readonly TextBox address = new TextBox();
        readonly Button connect = new Button(), retry = new Button();
        readonly RectangleF closeBox = new RectangleF(W - 38, 4, 34, 34);
        float phase;
        bool busy = true;
        string status = "Finding your Smart Channel box…";

        public Splash(string forced)
        {
            this.forced = forced;
            using (var g = Graphics.FromHwnd(IntPtr.Zero)) k = g.DpiX / 96f;
            Text = "Smart Channel";
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.CenterScreen;
            AutoScaleMode = AutoScaleMode.None;
            ClientSize = new Size(S(W), S(H));
            DoubleBuffered = true;
            BackColor = Ink;
            KeyPreview = true;
            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

            address.Font = new Font("Segoe UI", 11f);
            address.BorderStyle = BorderStyle.FixedSingle;
            address.BackColor = Color.FromArgb(34, 14, 70);
            address.ForeColor = Color.White;
            address.Location = new Point(S(40), S(254));
            address.Width = S(200);
            address.KeyDown += (s, e) => { if (e.KeyCode == Keys.Enter) { e.SuppressKeyPress = true; TryAddress(); } };
            address.HandleCreated += (s, e) => SendMessage(address.Handle, 0x1501, (IntPtr)1, "Box address, e.g. 192.168.1.50");
            Style(connect, "Connect", Color.FromArgb(255, 63, 164), new RectangleF(250, 252, 84, 32));
            Style(retry, "Search again", Color.FromArgb(56, 214, 255), new RectangleF(342, 252, 98, 32));
            connect.Click += (s, e) => TryAddress();
            retry.Click += (s, e) => Run(null);
            Controls.AddRange(new Control[] { address, connect, retry });
            ShowManual(false);
            anim.Tick += (s, e) => { phase = (phase + 0.012f) % 1f; Invalidate(); };
        }

        int S(float v) { return (int)Math.Round(v * k); }

        void Style(Button b, string text, Color c, RectangleF r)
        {
            b.Text = text;
            b.FlatStyle = FlatStyle.Flat;
            b.FlatAppearance.BorderSize = 0;
            b.FlatAppearance.MouseOverBackColor = ControlPaint.Light(c, 0.4f);
            b.BackColor = c; b.ForeColor = Ink; b.UseVisualStyleBackColor = false;
            b.Font = new Font("Segoe UI Semibold", 10f);
            b.Cursor = Cursors.Hand;
            b.Bounds = new Rectangle(S(r.X), S(r.Y), S(r.Width), S(r.Height));
        }

        protected override CreateParams CreateParams
        {
            get { var cp = base.CreateParams; cp.ClassStyle |= 0x20000; return cp; }   // drop shadow
        }

        protected override void OnHandleCreated(EventArgs e)
        {
            base.OnHandleCreated(e);
            try { int round = 2; DwmSetWindowAttribute(Handle, 33, ref round, 4); } catch { }   // rounded corners on Windows 11
        }

        bool still;   // snapshot mode: no searching, no animation

        protected override void OnShown(EventArgs e) { base.OnShown(e); if (still) return; anim.Start(); Run(forced); }

        protected override void OnFormClosed(FormClosedEventArgs e) { anim.Stop(); base.OnFormClosed(e); }

        async void Run(string first)
        {
            try
            {
                Busy("Finding your Smart Channel box…");
                string host = Box.Clean(first ?? Box.Saved());
                if (host.Length > 0)
                {
                    Busy("Connecting to your box…");
                    if (await Task.Run(() => Box.IsBox(host, 2500))) { Launch(host); return; }
                }
                Busy("Looking for your box on the Wi-Fi…");
                string found = await Box.Find(Box.Neighbours());
                if (found != null) { Launch(found); return; }
                Failed("Couldn't find the box. Check it's switched on and on the same Wi-Fi, or type its address:", host);
            }
            catch (Exception ex) { Failed("Something went wrong (" + ex.Message + "). Type the box's address:", null); }
        }

        async void TryAddress()
        {
            string host = Box.Clean(address.Text);
            if (host.Length == 0) { address.Focus(); return; }
            Busy("Connecting to " + host + "…");
            if (await Task.Run(() => Box.IsBox(host, 3000))) Launch(host);
            else Failed("Nothing answered at " + host + ". The box's address is in its network settings.", null);
        }

        void Launch(string host)
        {
            Box.Save(host);
            Busy("Opening Smart Channel…");
            string url = "http://" + host + ":" + Box.Port + "/";
            try { Process.Start(new ProcessStartInfo("msedge.exe", "--app=" + url + " --window-size=1280,820") { UseShellExecute = true }); }
            catch { try { Process.Start(url); } catch { } }
            var t = new Timer { Interval = 1500 };
            t.Tick += (s, e) => { t.Stop(); Close(); };
            t.Start();
        }

        void Busy(string text) { busy = true; status = text; ShowManual(false); Invalidate(); }

        void Failed(string text, string prefill)
        {
            busy = false; status = text;
            if (!string.IsNullOrEmpty(prefill) && address.Text.Length == 0) address.Text = prefill;
            ShowManual(true);
            address.Focus(); address.SelectAll();
            Invalidate();
        }

        void ShowManual(bool on) { address.Visible = connect.Visible = retry.Visible = on; }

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
            ReleaseCapture(); SendMessage(Handle, 0xA1, (IntPtr)2, IntPtr.Zero);   // drag the window
        }

        protected override void OnPaintBackground(PaintEventArgs e) { }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;
            g.TextRenderingHint = TextRenderingHint.AntiAliasGridFit;
            g.ScaleTransform(k, k);
            Art.Scene(g, W, H, Horizon, 84, phase, 2, 1.2f);
            Title(g);

            var panel = busy ? new RectangleF(70, 206, 340, 60) : new RectangleF(20, 200, 440, 92);
            using (var path = Art.Rounded(panel, 14))
            using (var fill = new SolidBrush(Color.FromArgb(190, 10, 2, 26)))
            using (var rim = new Pen(Color.FromArgb(100, 255, 79, 176), 1f))
            { g.FillPath(fill, path); g.DrawPath(rim, path); }

            if (busy)
            {
                // a scanner light sliding back and forth
                var track = new RectangleF(170, 220, 140, 3);
                using (var b = new SolidBrush(Color.FromArgb(50, 255, 255, 255))) g.FillRectangle(b, track);
                float x = track.X + (track.Width - 40) * (float)(0.5 - 0.5 * Math.Cos(phase * Math.PI * 4));
                var seg = new RectangleF(x, track.Y - 1, 40, 5);
                using (var b = new LinearGradientBrush(new RectangleF(seg.X - 1, seg.Y, seg.Width + 2, seg.Height), Color.FromArgb(255, 63, 164), Color.FromArgb(56, 214, 255), 0f))
                    g.FillRectangle(b, seg);
            }

            var words = busy ? new RectangleF(70, 230, 340, 30) : new RectangleF(34, 206, 412, 44);
            using (var f = new Font("Segoe UI", 14f, FontStyle.Regular, GraphicsUnit.Pixel))
            using (var fmt = new StringFormat { Alignment = StringAlignment.Center, LineAlignment = StringAlignment.Center })
            using (var b = new SolidBrush(Color.FromArgb(238, 230, 255)))
                g.DrawString(status, f, b, words, fmt);

            using (var pen = new Pen(Color.FromArgb(210, 230, 220, 255), 1.6f))
            { g.DrawLine(pen, W - 27, 15, W - 15, 27); g.DrawLine(pen, W - 15, 15, W - 27, 27); }
        }

        static FontFamily Family(string name)
        {
            try { return new FontFamily(name); } catch { return new FontFamily(GenericFontFamilies.SansSerif); }
        }

        void Title(Graphics g)
        {
            using (var black = Family("Segoe UI Black"))
            using (var path = new GraphicsPath())
            using (var fmt = new StringFormat { Alignment = StringAlignment.Center })
            {
                path.AddString("CHANNEL", black, (int)FontStyle.Italic, 60f, new RectangleF(0, 70, W, 90), fmt);
                var r = path.GetBounds();
                using (var glow = new Pen(Color.FromArgb(110, 255, 63, 164), 10f) { LineJoin = LineJoin.Round }) g.DrawPath(glow, path);
                using (var outline = new Pen(Ink, 5f) { LineJoin = LineJoin.Round }) g.DrawPath(outline, path);
                using (var chrome = new LinearGradientBrush(new RectangleF(r.X, r.Y - 1, r.Width, r.Height + 2), Color.White, Color.White, 90f))
                {
                    var blend = new ColorBlend(6);
                    blend.Colors = new[] { Color.White, Color.FromArgb(196, 230, 255), Color.FromArgb(104, 80, 176),
                                           Color.FromArgb(40, 18, 86), Color.FromArgb(255, 150, 214), Color.FromArgb(255, 244, 252) };
                    blend.Positions = new[] { 0f, 0.44f, 0.5f, 0.54f, 0.8f, 1f };
                    chrome.InterpolationColors = blend;
                    g.FillPath(chrome, path);
                }
                using (var shine = new Pen(Color.FromArgb(120, 255, 255, 255), 0.8f)) g.DrawPath(shine, path);
            }
            using (var script = Family("Segoe Script"))
            using (var path = new GraphicsPath())
            {
                path.AddString("Smart", script, (int)FontStyle.Bold, 42f, PointF.Empty, StringFormat.GenericDefault);
                using (var m = new Matrix()) { m.Translate(84, 30); m.Rotate(-9f); path.Transform(m); }
                var r = path.GetBounds();
                using (var glow = new Pen(Color.FromArgb(80, 255, 63, 164), 9f) { LineJoin = LineJoin.Round }) g.DrawPath(glow, path);
                using (var outline = new Pen(Ink, 4f) { LineJoin = LineJoin.Round }) g.DrawPath(outline, path);
                using (var pink = new LinearGradientBrush(new RectangleF(r.X, r.Y - 1, r.Width, r.Height + 2), Color.FromArgb(255, 160, 220), Color.FromArgb(255, 46, 136), 90f))
                    g.FillPath(pink, path);
            }
        }

        /// <summary>Saves a picture of the window (for checking the design): state "failed" shows the address box.</summary>
        public static void Snapshot(string file, string state)
        {
            using (var f = new Splash(null))
            {
                f.still = true; f.phase = 0.3f;
                f.ShowInTaskbar = false;
                f.StartPosition = FormStartPosition.Manual;
                f.Location = new Point(-10000, -10000);
                f.Show();
                if (state == "failed") f.Failed("Couldn't find the box. Check it's switched on and on the same Wi-Fi, or type its address:", "192.168.1.50");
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

    /// <summary>The artwork: an 80s sunset with a neon grid, for the splash screen and the app icon.</summary>
    static class Art
    {
        public static GraphicsPath Rounded(RectangleF r, float rad)
        {
            var p = new GraphicsPath();
            float d = rad * 2;
            p.AddArc(r.X, r.Y, d, d, 180, 90);
            p.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            p.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            p.CloseFigure();
            return p;
        }

        static Color Lerp(Color a, Color b, float t)
        {
            t = Math.Max(0, Math.Min(1, t));
            return Color.FromArgb((int)(a.R + (b.R - a.R) * t), (int)(a.G + (b.G - a.G) * t), (int)(a.B + (b.B - a.B) * t));
        }

        /// <summary>Sky, striped sun, glowing horizon and neon grid. phase 0..1 scrolls the grid towards you; detail 0..2.</summary>
        public static void Scene(Graphics g, float w, float h, float horizon, float sunR, float phase, int detail, float line)
        {
            Color skyTop = Color.FromArgb(12, 3, 32), skyBottom = Color.FromArgb(88, 16, 100);
            using (var b = new LinearGradientBrush(new RectangleF(0, -1, w, horizon + 2), skyTop, skyBottom, 90f))
                g.FillRectangle(b, 0, 0, w, horizon);

            var state = g.Save();
            g.SetClip(new RectangleF(0, 0, w, horizon), CombineMode.Intersect);
            if (detail >= 2)
                for (int i = 3; i >= 1; i--)
                {
                    float gr = sunR * (1 + i * 0.09f);
                    using (var b = new SolidBrush(Color.FromArgb(24, 255, 70, 160)))
                        g.FillEllipse(b, w / 2 - gr, horizon - gr, gr * 2, gr * 2);
                }
            var sun = new RectangleF(w / 2 - sunR, horizon - sunR, sunR * 2, sunR * 2);
            using (var b = new LinearGradientBrush(new RectangleF(sun.X, sun.Y - 1, sun.Width, sunR + 2), Color.FromArgb(255, 232, 110), Color.FromArgb(255, 46, 136), 90f))
                g.FillEllipse(b, sun);
            int stripes = detail >= 2 ? 5 : detail == 1 ? 3 : 0;
            using (var disc = new GraphicsPath())
            {
                disc.AddEllipse(sun);
                g.SetClip(disc, CombineMode.Intersect);   // the stripes only cut into the sun, not the glow around it
                for (int i = 0; i < stripes; i++)
                {
                    float y = horizon - sunR * (0.55f - i * (0.5f / stripes));
                    float th = sunR * (detail >= 2 ? 0.03f + i * 0.02f : 0.07f + i * 0.05f);
                    using (var b = new SolidBrush(Lerp(skyTop, skyBottom, y / horizon)))
                        g.FillRectangle(b, sun.X - 1, y, sun.Width + 2, th);
                }
            }
            g.Restore(state);

            using (var b = new LinearGradientBrush(new RectangleF(0, horizon - 1, w, h - horizon + 2), Color.FromArgb(32, 6, 60), Color.FromArgb(8, 1, 22), 90f))
                g.FillRectangle(b, 0, horizon, w, h - horizon);
            if (detail >= 1)
            {
                state = g.Save();
                g.SetClip(new RectangleF(0, horizon, w, h - horizon), CombineMode.Intersect);
                int n = detail >= 2 ? 10 : 3;
                float spread = detail >= 2 ? 0.13f : 0.32f;
                using (var pen = new Pen(Color.FromArgb(150, 56, 232, 255), line))
                {
                    for (int i = -n; i <= n; i++)
                        g.DrawLine(pen, w / 2 + i * w * 0.03f, horizon, w / 2 + i * w * spread, h);
                    int rows = detail >= 2 ? 7 : 2;
                    for (int j = 0; j < rows; j++)
                    {
                        float t = (j + phase) / rows;
                        pen.Color = Color.FromArgb((int)(30 + 190 * t), 56, 232, 255);
                        float y = horizon + (h - horizon) * t * t;
                        g.DrawLine(pen, 0, y, w, y);
                    }
                }
                g.Restore(state);
            }
            using (var glow = new Pen(Color.FromArgb(80, 255, 79, 176), line * 4)) g.DrawLine(glow, 0, horizon, w, horizon);
            using (var pen = new Pen(Color.FromArgb(255, 130, 205), line * 1.3f)) g.DrawLine(pen, 0, horizon, w, horizon);
        }

        static Bitmap Render(int s)
        {
            float pad = s >= 32 ? s / 32f : 0;
            var r = new RectangleF(pad, pad, s - 2 * pad, s - 2 * pad);
            int detail = s >= 128 ? 2 : s >= 32 ? 1 : 0;
            using (var art = new Bitmap(s, s, PixelFormat.Format32bppArgb))
            {
                using (var g = Graphics.FromImage(art))
                {
                    g.SmoothingMode = SmoothingMode.AntiAlias;
                    g.PixelOffsetMode = PixelOffsetMode.HighQuality;
                    g.TranslateTransform(r.X, r.Y);
                    Scene(g, r.Width, r.Height, r.Height * 0.62f, r.Width * 0.33f, 0.35f, detail, Math.Max(1f, s / 96f));
                }
                var bmp = new Bitmap(s, s, PixelFormat.Format32bppArgb);
                using (var g = Graphics.FromImage(bmp))
                using (var shape = Rounded(r, r.Width * 0.2f))
                using (var tex = new TextureBrush(art))
                {
                    g.SmoothingMode = SmoothingMode.AntiAlias;
                    g.PixelOffsetMode = PixelOffsetMode.HighQuality;
                    g.Clear(Color.Transparent);
                    g.FillPath(tex, shape);
                    if (s >= 48)
                        using (var rim = new Pen(Color.FromArgb(90, 255, 255, 255), s / 96f)) g.DrawPath(rim, shape);
                }
                return bmp;
            }
        }

        public static byte[] Png(int s)
        {
            using (var bmp = Render(s))
            using (var ms = new MemoryStream()) { bmp.Save(ms, ImageFormat.Png); return ms.ToArray(); }
        }

        /// <summary>A 32-bit icon image in the classic format (small sizes are safest this way).</summary>
        static byte[] Dib(int s)
        {
            using (var bmp = Render(s))
            using (var ms = new MemoryStream())
            using (var w = new BinaryWriter(ms))
            {
                int maskRow = ((s + 31) / 32) * 4;
                w.Write(40); w.Write(s); w.Write(s * 2); w.Write((short)1); w.Write((short)32);
                w.Write(0); w.Write(s * s * 4 + maskRow * s); w.Write(0); w.Write(0); w.Write(0); w.Write(0);
                for (int y = s - 1; y >= 0; y--)
                    for (int x = 0; x < s; x++)
                    {
                        var c = bmp.GetPixel(x, y);
                        w.Write(c.B); w.Write(c.G); w.Write(c.R); w.Write(c.A);
                    }
                w.Write(new byte[maskRow * s]);
                w.Flush();
                return ms.ToArray();
            }
        }

        public static void WriteIcon(string path)
        {
            int[] sizes = { 256, 64, 48, 32, 24, 16 };
            var images = sizes.Select(s => s >= 256 ? Png(s) : Dib(s)).ToArray();
            using (var f = new FileStream(path, FileMode.Create))
            using (var w = new BinaryWriter(f))
            {
                w.Write((short)0); w.Write((short)1); w.Write((short)sizes.Length);
                int offset = 6 + 16 * sizes.Length;
                for (int i = 0; i < sizes.Length; i++)
                {
                    int s = sizes[i];
                    w.Write((byte)(s >= 256 ? 0 : s)); w.Write((byte)(s >= 256 ? 0 : s));
                    w.Write((byte)0); w.Write((byte)0);
                    w.Write((short)1); w.Write((short)32);
                    w.Write(images[i].Length); w.Write(offset);
                    offset += images[i].Length;
                }
                foreach (var img in images) w.Write(img);
            }
        }
    }
}
