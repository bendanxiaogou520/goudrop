using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace PhoneStatusTrayApp
{
    public enum ConnState
    {
        Disconnected = 0,
        Connecting = 1,
        ConnectedWifi = 2,
        ConnectedUsb = 3
    }

    public class TraySettings
    {
        public int x = -1;
        public int y = -1;
        public bool showCapsule = true;
    }

    public class LastPhoneState
    {
        public string ip = "";
        public int port = 5555;
        public string target = "";
        public List<string> history = new List<string>();
        public string updatedAt = "";
    }

    public class StatusSnapshot
    {
        public ConnState State = ConnState.Disconnected;
        public string Model = "";
        public string Serial = "";
    }

    public class CapsuleForm : Form
    {
        private ConnState _state = ConnState.Disconnected;
        private string _labelText = "手机未连接";
        private bool _dragging = false;
        private bool _moved = false;
        private float _scale = 1.0f;
        private Point _dragStartMouse;
        private Point _dragStartForm;
        private readonly Action _onDoubleClick;
        private readonly Action<Point> _onMoved;

        [DllImport("user32.dll")]
        private static extern bool ReleaseCapture();

        protected override CreateParams CreateParams
        {
            get
            {
                CreateParams cp = base.CreateParams;
                cp.ExStyle |= 0x00000080; // WS_EX_TOOLWINDOW: hide from Alt+Tab
                return cp;
            }
        }

        public CapsuleForm(ContextMenuStrip menu, Action onDoubleClick, Action<Point> onMoved)
        {
            _onDoubleClick = onDoubleClick;
            _onMoved = onMoved;

            Text = "手机连接状态";
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.Manual;
            ShowInTaskbar = false;
            TopMost = true;
            DoubleBuffered = true;
            using (Graphics g = CreateGraphics())
            {
                _scale = Math.Max(1.0f, g.DpiX / 96f);
            }
            Width = (int)(196 * _scale);
            Height = (int)(36 * _scale);
            Opacity = 0.92;
            BackColor = Color.FromArgb(28, 28, 30);
            ContextMenuStrip = menu;

            UpdateRoundedRegion();
        }

        public float DpiScale
        {
            get { return _scale; }
        }

        protected override void OnSizeChanged(EventArgs e)
        {
            base.OnSizeChanged(e);
            UpdateRoundedRegion();
        }

        private void UpdateRoundedRegion()
        {
            using (GraphicsPath path = CreateRoundRect(new Rectangle(0, 0, Width, Height), Height / 2))
            {
                Region = new Region(path);
            }
        }

        public void SetStatus(ConnState state, string model)
        {
            _state = state;
            if (state == ConnState.ConnectedWifi)
            {
                _labelText = "手机已连接 · 无线";
            }
            else if (state == ConnState.ConnectedUsb)
            {
                _labelText = "手机已连接 · 有线";
            }
            else if (state == ConnState.Connecting)
            {
                _labelText = "正在连接手机...";
            }
            else
            {
                _labelText = "手机未连接";
            }
            Invalidate();
        }

        protected override void OnMouseDown(MouseEventArgs e)
        {
            base.OnMouseDown(e);
            if (e.Button == MouseButtons.Left)
            {
                _dragging = true;
                _moved = false;
                _dragStartMouse = Control.MousePosition;
                _dragStartForm = Location;
            }
        }

        protected override void OnMouseMove(MouseEventArgs e)
        {
            base.OnMouseMove(e);
            if (_dragging)
            {
                Point cur = Control.MousePosition;
                int dx = cur.X - _dragStartMouse.X;
                int dy = cur.Y - _dragStartMouse.Y;
                if (Math.Abs(dx) > 3 || Math.Abs(dy) > 3)
                {
                    _moved = true;
                }
                if (_moved)
                {
                    Location = new Point(_dragStartForm.X + dx, _dragStartForm.Y + dy);
                }
            }
        }

        protected override void OnMouseUp(MouseEventArgs e)
        {
            base.OnMouseUp(e);
            if (e.Button == MouseButtons.Left && _dragging)
            {
                _dragging = false;
                if (_moved && _onMoved != null)
                {
                    _onMoved(Location);
                }
            }
        }

        protected override void OnMouseDoubleClick(MouseEventArgs e)
        {
            base.OnMouseDoubleClick(e);
            if (e.Button == MouseButtons.Left && !_moved && _onDoubleClick != null)
            {
                _onDoubleClick();
            }
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            base.OnPaint(e);
            Graphics g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.TextRenderingHint = System.Drawing.Text.TextRenderingHint.ClearTypeGridFit;

            Rectangle rect = new Rectangle(0, 0, Width - 1, Height - 1);
            using (GraphicsPath borderPath = CreateRoundRect(rect, (Height - 1) / 2))
            {
                using (SolidBrush bgBrush = new SolidBrush(Color.FromArgb(28, 28, 30)))
                {
                    g.FillPath(bgBrush, borderPath);
                }
                using (Pen borderPen = new Pen(Color.FromArgb(72, 255, 255, 255), 1f))
                {
                    g.DrawPath(borderPen, borderPath);
                }
            }

            Color dotColor = Color.FromArgb(142, 142, 147);
            if (_state == ConnState.ConnectedWifi || _state == ConnState.ConnectedUsb)
            {
                dotColor = Color.FromArgb(48, 209, 88);
            }
            else if (_state == ConnState.Connecting)
            {
                dotColor = Color.FromArgb(10, 132, 255);
            }

            int dotSize = (int)(10 * _scale);
            int dotX = (int)(14 * _scale);
            int dotY = (Height - dotSize) / 2;

            if (_state == ConnState.ConnectedWifi || _state == ConnState.ConnectedUsb)
            {
                using (SolidBrush glowBrush = new SolidBrush(Color.FromArgb(70, dotColor)))
                {
                    g.FillEllipse(glowBrush, dotX - 2, dotY - 2, dotSize + 4, dotSize + 4);
                }
            }

            using (SolidBrush dotBrush = new SolidBrush(dotColor))
            {
                g.FillEllipse(dotBrush, dotX, dotY, dotSize, dotSize);
            }

            int gap = (int)(9 * _scale);
            int rightPad = (int)(14 * _scale);
            Rectangle textRect = new Rectangle(dotX + dotSize + gap, 0, Width - (dotX + dotSize + gap + rightPad), Height);
            using (Font font = new Font("Microsoft YaHei UI", 9.5f, FontStyle.Bold, GraphicsUnit.Point))
            using (SolidBrush textBrush = new SolidBrush(Color.White))
            using (StringFormat sf = new StringFormat())
            {
                sf.Alignment = StringAlignment.Near;
                sf.LineAlignment = StringAlignment.Center;
                sf.Trimming = StringTrimming.EllipsisCharacter;
                g.DrawString(_labelText, font, textBrush, textRect, sf);
            }
        }

        private static GraphicsPath CreateRoundRect(Rectangle r, int radius)
        {
            GraphicsPath path = new GraphicsPath();
            int d = radius * 2;
            path.AddArc(r.X, r.Y, d, d, 180, 90);
            path.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            path.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            path.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            path.CloseFigure();
            return path;
        }
    }

    public class TrayContext : ApplicationContext
    {
        private static readonly string BASE_DIR = AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\');
        private static readonly string SETTINGS_PATH = Path.Combine(BASE_DIR, "tray-settings.json");
        private static readonly string LAST_PHONE_PATH = Path.Combine(BASE_DIR, "last-phone.json");
        private static readonly string LAUNCH_VBS = Path.Combine(BASE_DIR, "launch.vbs");
        private static readonly string LAUNCH_PS1 = Path.Combine(BASE_DIR, "launch.ps1");
        private static readonly string RECONNECT_PS1 = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Desktop), "phone-reconnect.ps1");
        private const int ADB_PORT = 5555;

        private readonly string _adbPath;
        private readonly string _scrcpyExe;
        private readonly JavaScriptSerializer _json = new JavaScriptSerializer();

        private readonly NotifyIcon _trayIcon;
        private readonly ContextMenuStrip _menu;
        private readonly ToolStripMenuItem _miStatus;
        private readonly ToolStripMenuItem _miToggleCapsule;
        private readonly CapsuleForm _capsule;
        private readonly System.Windows.Forms.Timer _pollTimer;
        private readonly System.Windows.Forms.Timer _autoReconnectTimer;
        private readonly System.Windows.Forms.Timer _clickTimer;

        private TraySettings _settings;
        private ConnState _currentState = ConnState.Disconnected;
        private string _currentModel = "";
        private string _currentSerial = "";
        private int _isChecking = 0;
        private int _isReconnecting = 0;
        private Icon _currentTrayIconHandle = null;
        private string _lastSavedTarget = "";

        [DllImport("user32.dll", SetLastError = true)]
        private static extern bool DestroyIcon(IntPtr hIcon);

        public TrayContext()
        {
            _adbPath = ResolveAdbPath();
            _scrcpyExe = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                @"Microsoft\WinGet\Packages\Genymobile.scrcpy_Microsoft.Winget.Source_8wekyb3d8bbwe\scrcpy-win64-v5.0.1\scrcpy.exe"
            );

            _settings = LoadSettings();

            _menu = new ContextMenuStrip();
            _miStatus = new ToolStripMenuItem("状态：正在检测...") { Enabled = false };
            ToolStripMenuItem miOpenTransfer = new ToolStripMenuItem("打开玽传", null, delegate { OpenTransferWeb(); });
            ToolStripMenuItem miOpenScrcpy = new ToolStripMenuItem("打开手机投屏", null, delegate { OpenScrcpy(); });
            ToolStripMenuItem miReconnect = new ToolStripMenuItem("立即重连手机", null, delegate { TriggerManualReconnect(); });
            _miToggleCapsule = new ToolStripMenuItem("显示桌面小胶囊", null, delegate { ToggleCapsule(); });
            _miToggleCapsule.Checked = _settings.showCapsule;
            ToolStripMenuItem miResetPos = new ToolStripMenuItem("重置胶囊位置", null, delegate { ResetCapsulePosition(); });
            ToolStripMenuItem miExit = new ToolStripMenuItem("退出", null, delegate { ExitApp(); });

            _menu.Items.Add(_miStatus);
            _menu.Items.Add(new ToolStripSeparator());
            _menu.Items.Add(miOpenTransfer);
            _menu.Items.Add(miOpenScrcpy);
            _menu.Items.Add(miReconnect);
            _menu.Items.Add(new ToolStripSeparator());
            _menu.Items.Add(_miToggleCapsule);
            _menu.Items.Add(miResetPos);
            _menu.Items.Add(new ToolStripSeparator());
            _menu.Items.Add(miExit);

            _capsule = new CapsuleForm(_menu, OpenTransferWeb, OnCapsuleMoved);
            ApplyCapsulePosition();
            if (_settings.showCapsule)
            {
                _capsule.Show();
                _capsule.BringToFront();
            }

            _trayIcon = new NotifyIcon();
            _trayIcon.ContextMenuStrip = _menu;
            UpdateVisuals(ConnState.Disconnected, "", "");
            _trayIcon.Visible = true;

            _clickTimer = new System.Windows.Forms.Timer { Interval = 220 };
            _clickTimer.Tick += delegate
            {
                _clickTimer.Stop();
                ToggleCapsule();
            };

            _trayIcon.MouseClick += delegate(object sender, MouseEventArgs e)
            {
                if (e.Button == MouseButtons.Left)
                {
                    _clickTimer.Stop();
                    _clickTimer.Start();
                }
            };

            _trayIcon.MouseDoubleClick += delegate(object sender, MouseEventArgs e)
            {
                if (e.Button == MouseButtons.Left)
                {
                    _clickTimer.Stop();
                    OpenTransferWeb();
                }
            };

            _pollTimer = new System.Windows.Forms.Timer { Interval = 5000 };
            _pollTimer.Tick += delegate { PollStatusAsync(false); };
            _pollTimer.Start();

            _autoReconnectTimer = new System.Windows.Forms.Timer { Interval = 30000 };
            _autoReconnectTimer.Tick += delegate
            {
                if (_currentState == ConnState.Disconnected)
                {
                    SilentAutoReconnectAsync();
                }
            };
            _autoReconnectTimer.Start();

            // Initial check + quick auto-reconnect on startup + ensure GouDrop receiver running
            Task.Run(async delegate
            {
                try
                {
                    if (File.Exists(LAUNCH_PS1))
                    {
                        RunProcessCapture(
                            "powershell.exe",
                            "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \"" + LAUNCH_PS1 + "\" -NoBrowser",
                            8000
                        );
                    }
                }
                catch { }
                StatusSnapshot snap = CheckAdbDevices();
                SafeUi(delegate { UpdateVisuals(snap.State, snap.Model, snap.Serial); });
                if (snap.State == ConnState.Disconnected)
                {
                    await Task.Delay(1500);
                    SilentAutoReconnectAsync();
                }
            });
        }

        private string ResolveAdbPath()
        {
            string[] candidates = new string[]
            {
                @"C:\android-toolchain\sdk\platform-tools\adb.exe",
                Path.Combine(
                    Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                    @"Microsoft\WinGet\Packages\Genymobile.scrcpy_Microsoft.Winget.Source_8wekyb3d8bbwe\scrcpy-win64-v5.0.1\adb.exe"
                )
            };
            foreach (string c in candidates)
            {
                if (File.Exists(c)) return c;
            }
            return "adb.exe";
        }

        private TraySettings LoadSettings()
        {
            try
            {
                if (File.Exists(SETTINGS_PATH))
                {
                    string txt = File.ReadAllText(SETTINGS_PATH, Encoding.UTF8);
                    TraySettings s = _json.Deserialize<TraySettings>(txt);
                    if (s != null) return s;
                }
            }
            catch { }
            return new TraySettings();
        }

        private void SaveSettings()
        {
            try
            {
                Directory.CreateDirectory(BASE_DIR);
                File.WriteAllText(SETTINGS_PATH, _json.Serialize(_settings), Encoding.UTF8);
            }
            catch { }
        }

        private void SaveLastPhone(string target)
        {
            try
            {
                if (string.IsNullOrEmpty(target) || target == _lastSavedTarget) return;
                Match m = Regex.Match(target ?? "", @"^(\d{1,3}(?:\.\d{1,3}){3}):(\d+)$");
                if (!m.Success) return;
                _lastSavedTarget = target;
                Directory.CreateDirectory(BASE_DIR);

                LastPhoneState prev = LoadLastPhone();
                List<string> merged = new List<string>();
                merged.Add(target);
                if (prev != null)
                {
                    if (prev.history != null)
                    {
                        foreach (string h in prev.history)
                        {
                            if (!string.IsNullOrEmpty(h) && !merged.Contains(h) && merged.Count < 10)
                            {
                                merged.Add(h);
                            }
                        }
                    }
                    if (!string.IsNullOrEmpty(prev.target) && !merged.Contains(prev.target) && merged.Count < 10)
                    {
                        merged.Add(prev.target);
                    }
                }

                LastPhoneState st = new LastPhoneState
                {
                    ip = m.Groups[1].Value,
                    port = int.Parse(m.Groups[2].Value),
                    target = target,
                    history = merged,
                    updatedAt = DateTime.UtcNow.ToString("o")
                };
                File.WriteAllText(LAST_PHONE_PATH, _json.Serialize(st), Encoding.UTF8);
            }
            catch { }
        }

        private LastPhoneState LoadLastPhone()
        {
            try
            {
                if (File.Exists(LAST_PHONE_PATH))
                {
                    string txt = File.ReadAllText(LAST_PHONE_PATH, Encoding.UTF8);
                    return _json.Deserialize<LastPhoneState>(txt);
                }
            }
            catch { }
            return null;
        }

        private void ApplyCapsulePosition()
        {
            Rectangle wa = Screen.PrimaryScreen.WorkingArea;
            float sc = _capsule.DpiScale;
            int defaultX = wa.Right - _capsule.Width - (int)(28 * sc);
            int defaultY = wa.Top + (int)(56 * sc);

            if (_settings.x >= 0 && _settings.y >= 0)
            {
                Rectangle savedRect = new Rectangle(_settings.x, _settings.y, _capsule.Width, _capsule.Height);
                bool visibleOnAny = false;
                foreach (Screen scr in Screen.AllScreens)
                {
                    if (scr.WorkingArea.IntersectsWith(savedRect))
                    {
                        visibleOnAny = true;
                        break;
                    }
                }
                if (visibleOnAny)
                {
                    _capsule.Location = new Point(_settings.x, _settings.y);
                    return;
                }
            }
            _capsule.Location = new Point(defaultX, defaultY);
        }

        private void ResetCapsulePosition()
        {
            _settings.x = -1;
            _settings.y = -1;
            _settings.showCapsule = true;
            _miToggleCapsule.Checked = true;
            SaveSettings();
            ApplyCapsulePosition();
            _capsule.Show();
        }

        private void OnCapsuleMoved(Point pt)
        {
            _settings.x = pt.X;
            _settings.y = pt.Y;
            SaveSettings();
        }

        private void ToggleCapsule()
        {
            _settings.showCapsule = !_settings.showCapsule;
            _miToggleCapsule.Checked = _settings.showCapsule;
            SaveSettings();
            if (_settings.showCapsule)
            {
                _capsule.Show();
            }
            else
            {
                _capsule.Hide();
            }
        }

        private void SafeUi(Action action)
        {
            try
            {
                if (_capsule != null && !_capsule.IsDisposed)
                {
                    if (_capsule.InvokeRequired)
                    {
                        _capsule.BeginInvoke(action);
                    }
                    else
                    {
                        action();
                    }
                }
            }
            catch { }
        }

        private void UpdateVisuals(ConnState state, string model, string serial)
        {
            _currentState = state;
            _currentModel = model ?? "";
            _currentSerial = serial ?? "";

            string statusLine;
            string tip;
            if (state == ConnState.ConnectedWifi)
            {
                string disp = string.IsNullOrEmpty(_currentModel) ? _currentSerial : _currentModel;
                statusLine = string.Format("状态：已连接（无线 · {0}）", disp);
                tip = string.Format("手机已连接（无线）\n{0}", disp);
            }
            else if (state == ConnState.ConnectedUsb)
            {
                string disp = string.IsNullOrEmpty(_currentModel) ? _currentSerial : _currentModel;
                statusLine = string.Format("状态：已连接（数据线 · {0}）", disp);
                tip = string.Format("手机已连接（有线）\n{0}", disp);
            }
            else if (state == ConnState.Connecting)
            {
                statusLine = "状态：正在尝试连接...";
                tip = "正在尝试连接手机...";
            }
            else
            {
                statusLine = "状态：手机未连接";
                tip = "手机未连接（右键可重连）";
            }

            _miStatus.Text = statusLine;
            _trayIcon.Text = tip.Length > 63 ? tip.Substring(0, 63) : tip;
            _capsule.SetStatus(state, _currentModel);

            Icon nextIcon = CreateTrayIcon(state);
            Icon prevIcon = _currentTrayIconHandle;
            _trayIcon.Icon = nextIcon;
            _currentTrayIconHandle = nextIcon;
            if (prevIcon != null)
            {
                try
                {
                    IntPtr h = prevIcon.Handle;
                    prevIcon.Dispose();
                    DestroyIcon(h);
                }
                catch { }
            }
        }

        private Icon CreateTrayIcon(ConnState state)
        {
            using (Bitmap bmp = new Bitmap(32, 32))
            using (Graphics g = Graphics.FromImage(bmp))
            {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                g.Clear(Color.Transparent);

                // Phone body
                Rectangle phoneRect = new Rectangle(6, 3, 16, 25);
                using (GraphicsPath p = CreateRoundRectPath(phoneRect, 3))
                using (SolidBrush bodyBrush = new SolidBrush(Color.FromArgb(44, 44, 46)))
                using (Pen borderPen = new Pen(Color.FromArgb(235, 235, 240), 2f))
                {
                    g.FillPath(bodyBrush, p);
                    g.DrawPath(borderPen, p);
                }

                // Screen notch / speaker bar
                using (Pen barPen = new Pen(Color.FromArgb(180, 180, 188), 1.6f))
                {
                    g.DrawLine(barPen, 12, 6, 16, 6);
                }

                // Big status badge at bottom-right
                Color dotColor = Color.FromArgb(142, 142, 147);
                if (state == ConnState.ConnectedWifi || state == ConnState.ConnectedUsb)
                {
                    dotColor = Color.FromArgb(52, 199, 89);
                }
                else if (state == ConnState.Connecting)
                {
                    dotColor = Color.FromArgb(10, 132, 255);
                }

                Rectangle dotRect = new Rectangle(17, 17, 13, 13);
                using (SolidBrush ringBrush = new SolidBrush(Color.FromArgb(24, 24, 26)))
                {
                    g.FillEllipse(ringBrush, 15, 15, 17, 17);
                }
                using (SolidBrush dotBrush = new SolidBrush(dotColor))
                {
                    g.FillEllipse(dotBrush, dotRect);
                }

                IntPtr hIcon = bmp.GetHicon();
                return Icon.FromHandle(hIcon);
            }
        }

        private static GraphicsPath CreateRoundRectPath(Rectangle r, int radius)
        {
            GraphicsPath path = new GraphicsPath();
            int d = radius * 2;
            path.AddArc(r.X, r.Y, d, d, 180, 90);
            path.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            path.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            path.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            path.CloseFigure();
            return path;
        }

        private string RunProcessCapture(string fileName, string args, int timeoutMs)
        {
            try
            {
                ProcessStartInfo psi = new ProcessStartInfo
                {
                    FileName = fileName,
                    Arguments = args,
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    StandardOutputEncoding = Encoding.UTF8
                };
                using (Process proc = Process.Start(psi))
                {
                    if (proc == null) return "";
                    string outText = proc.StandardOutput.ReadToEnd();
                    proc.WaitForExit(timeoutMs);
                    return outText ?? "";
                }
            }
            catch
            {
                return "";
            }
        }

        private StatusSnapshot CheckAdbDevices()
        {
            StatusSnapshot snap = new StatusSnapshot();
            string output = RunProcessCapture(_adbPath, "devices -l", 5000);
            string[] lines = output.Split(new char[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries);

            string wifiSerial = "";
            string wifiModel = "";
            string usbSerial = "";
            string usbModel = "";

            foreach (string raw in lines)
            {
                string line = raw.Trim();
                if (line.Length == 0 || line.StartsWith("List of devices")) continue;
                Match m = Regex.Match(line, @"^(\S+)\s+(\S+)(.*)$");
                if (!m.Success) continue;
                string serial = m.Groups[1].Value;
                string state = m.Groups[2].Value;
                string rest = m.Groups[3].Value;
                if (state != "device") continue;

                Match mm = Regex.Match(rest, @"model:(\S+)");
                string model = mm.Success ? mm.Groups[1].Value.Replace("_", " ") : serial;
                bool isWifi = Regex.IsMatch(serial, @"^(\d{1,3}\.){3}\d{1,3}:\d+$");
                if (isWifi && string.IsNullOrEmpty(wifiSerial))
                {
                    wifiSerial = serial;
                    wifiModel = model;
                }
                else if (!isWifi && string.IsNullOrEmpty(usbSerial))
                {
                    usbSerial = serial;
                    usbModel = model;
                }
            }

            if (!string.IsNullOrEmpty(wifiSerial))
            {
                snap.State = ConnState.ConnectedWifi;
                snap.Serial = wifiSerial;
                snap.Model = wifiModel;
                SaveLastPhone(wifiSerial);
            }
            else if (!string.IsNullOrEmpty(usbSerial))
            {
                snap.State = ConnState.ConnectedUsb;
                snap.Serial = usbSerial;
                snap.Model = usbModel;
            }
            return snap;
        }

        private void PollStatusAsync(bool forceReconnectCheck)
        {
            if (Interlocked.CompareExchange(ref _isChecking, 1, 0) != 0) return;
            Task.Run(delegate
            {
                try
                {
                    if (Volatile.Read(ref _isReconnecting) == 1) return;
                    StatusSnapshot snap = CheckAdbDevices();
                    SafeUi(delegate { UpdateVisuals(snap.State, snap.Model, snap.Serial); });
                }
                finally
                {
                    Interlocked.Exchange(ref _isChecking, 0);
                }
            });
        }

        private bool ProbePort(string ip, int port, int timeoutMs)
        {
            try
            {
                using (TcpClient client = new TcpClient())
                {
                    IAsyncResult ar = client.BeginConnect(ip, port, null, null);
                    bool ok = ar.AsyncWaitHandle.WaitOne(timeoutMs, false);
                    if (ok && client.Connected)
                    {
                        client.EndConnect(ar);
                        return true;
                    }
                    return false;
                }
            }
            catch
            {
                return false;
            }
        }

        private bool TryAdbConnect(string target)
        {
            if (string.IsNullOrEmpty(target)) return false;
            RunProcessCapture(_adbPath, "connect " + target, 6000);
            string echo = RunProcessCapture(_adbPath, "-s " + target + " shell echo ok", 4000);
            if (echo.IndexOf("ok", StringComparison.Ordinal) >= 0)
            {
                SaveLastPhone(target);
                return true;
            }
            RunProcessCapture(_adbPath, "disconnect " + target, 4000);
            return false;
        }

        private void SilentAutoReconnectAsync()
        {
            if (Interlocked.CompareExchange(ref _isReconnecting, 1, 0) != 0) return;
            SafeUi(delegate { UpdateVisuals(ConnState.Connecting, "", ""); });

            Task.Run(delegate
            {
                try
                {
                    // 0. Check if already connected or clean stale entries
                    string rawDevs = RunProcessCapture(_adbPath, "devices", 4000);
                    foreach (string raw in rawDevs.Split(new char[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries))
                    {
                        Match m = Regex.Match(raw.Trim(), @"^(\S+)\s+(offline|unauthorized)");
                        if (m.Success)
                        {
                            RunProcessCapture(_adbPath, "disconnect " + m.Groups[1].Value, 3000);
                        }
                    }

                    StatusSnapshot pre = CheckAdbDevices();
                    if (pre.State != ConnState.Disconnected)
                    {
                        SafeUi(delegate { UpdateVisuals(pre.State, pre.Model, pre.Serial); });
                        return;
                    }

                    // 1. Hotspot default gateways + remembered last IP
                    List<string> candidates = new List<string>();
                    HashSet<string> seen = new HashSet<string>();

                    try
                    {
                        foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
                        {
                            if (ni.OperationalStatus != OperationalStatus.Up) continue;
                            if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                            foreach (GatewayIPAddressInformation gw in ni.GetIPProperties().GatewayAddresses)
                            {
                                string gip = gw.Address.ToString();
                                if (Regex.IsMatch(gip, @"^(\d{1,3}\.){3}\d{1,3}$") && gip != "0.0.0.0")
                                {
                                    string t = gip + ":" + ADB_PORT;
                                    if (seen.Add(t)) candidates.Add(t);
                                }
                            }
                        }
                    }
                    catch { }

                    LastPhoneState last = LoadLastPhone();
                    if (last != null)
                    {
                        List<string> histTargets = new List<string>();
                        if (!string.IsNullOrEmpty(last.target)) histTargets.Add(last.target);
                        if (last.history != null) histTargets.AddRange(last.history);
                        foreach (string ht in histTargets)
                        {
                            if (string.IsNullOrEmpty(ht)) continue;
                            if (seen.Add(ht)) candidates.Add(ht);
                            string hip = ht.Split(':')[0];
                            string t2 = hip + ":" + ADB_PORT;
                            if (seen.Add(t2)) candidates.Add(t2);
                        }
                    }

                    foreach (string cand in candidates)
                    {
                        string[] parts = cand.Split(':');
                        string ip = parts[0];
                        int port = parts.Length > 1 ? int.Parse(parts[1]) : ADB_PORT;
                        if (ProbePort(ip, port, 400))
                        {
                            if (TryAdbConnect(cand))
                            {
                                StatusSnapshot okSnap = CheckAdbDevices();
                                SafeUi(delegate { UpdateVisuals(okSnap.State, okSnap.Model, okSnap.Serial); });
                                return;
                            }
                        }
                    }

                    // 2. Android 11+ mDNS auto discovery
                    string mdns = RunProcessCapture(_adbPath, "mdns services", 4000);
                    foreach (string row in mdns.Split(new char[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries))
                    {
                        if (row.IndexOf("_adb-tls-connect._tcp", StringComparison.Ordinal) >= 0)
                        {
                            Match mm = Regex.Match(row, @"((\d{1,3}\.){3}\d{1,3}:\d+)");
                            if (mm.Success && TryAdbConnect(mm.Groups[1].Value))
                            {
                                StatusSnapshot okSnap = CheckAdbDevices();
                                SafeUi(delegate { UpdateVisuals(okSnap.State, okSnap.Model, okSnap.Serial); });
                                return;
                            }
                        }
                    }

                    StatusSnapshot after = CheckAdbDevices();
                    SafeUi(delegate { UpdateVisuals(after.State, after.Model, after.Serial); });
                }
                finally
                {
                    Interlocked.Exchange(ref _isReconnecting, 0);
                }
            });
        }

        private void TriggerManualReconnect()
        {
            if (Interlocked.CompareExchange(ref _isReconnecting, 1, 0) != 0) return;
            SafeUi(delegate { UpdateVisuals(ConnState.Connecting, "", ""); });

            Task.Run(delegate
            {
                try
                {
                    if (File.Exists(RECONNECT_PS1))
                    {
                        RunProcessCapture(
                            "powershell.exe",
                            "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \"" + RECONNECT_PS1 + "\" -NoPause -NoScrcpy",
                            25000
                        );
                    }
                    StatusSnapshot snap = CheckAdbDevices();
                    SafeUi(delegate { UpdateVisuals(snap.State, snap.Model, snap.Serial); });
                }
                finally
                {
                    Interlocked.Exchange(ref _isReconnecting, 0);
                }
            });
        }

        private void OpenTransferWeb()
        {
            try
            {
                if (File.Exists(LAUNCH_VBS))
                {
                    Process.Start(new ProcessStartInfo
                    {
                        FileName = "wscript.exe",
                        Arguments = "\"" + LAUNCH_VBS + "\"",
                        WorkingDirectory = BASE_DIR,
                        UseShellExecute = true
                    });
                }
            }
            catch { }
        }

        private void OpenScrcpy()
        {
            try
            {
                if (Process.GetProcessesByName("scrcpy").Length > 0) return;
                if (File.Exists(_scrcpyExe))
                {
                    string args = string.IsNullOrEmpty(_currentSerial)
                        ? "--no-audio"
                        : "--no-audio -s " + _currentSerial;
                    ProcessStartInfo psi = new ProcessStartInfo
                    {
                        FileName = _scrcpyExe,
                        Arguments = args,
                        WorkingDirectory = Path.GetDirectoryName(_scrcpyExe),
                        UseShellExecute = false,
                        CreateNoWindow = true
                    };
                    psi.EnvironmentVariables["ADB"] = _adbPath;
                    Process.Start(psi);
                }
            }
            catch { }
        }

        private void ExitApp()
        {
            try
            {
                _pollTimer.Stop();
                _autoReconnectTimer.Stop();
                _clickTimer.Stop();
                _trayIcon.Visible = false;
                _trayIcon.Dispose();
                if (_currentTrayIconHandle != null)
                {
                    IntPtr h = _currentTrayIconHandle.Handle;
                    _currentTrayIconHandle.Dispose();
                    DestroyIcon(h);
                }
                _capsule.Close();
            }
            catch { }
            ExitThread();
        }
    }

    internal static class Program
    {
        [DllImport("user32.dll")]
        private static extern bool SetProcessDPIAware();

        [STAThread]
        private static void Main()
        {
            Application.ThreadException += delegate(object s, System.Threading.ThreadExceptionEventArgs e)
            {
                LogFatal(e.Exception);
            };
            AppDomain.CurrentDomain.UnhandledException += delegate(object s, UnhandledExceptionEventArgs e)
            {
                LogFatal(e.ExceptionObject);
            };

            bool createdNew;
            using (Mutex mutex = new Mutex(true, "Global\\AntigravityPhoneStatusTray", out createdNew))
            {
                if (!createdNew) return;
                try { SetProcessDPIAware(); } catch { }
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                Application.Run(new TrayContext());
            }
        }

        private static void LogFatal(object ex)
        {
            try
            {
                string p = Path.Combine(Path.GetTempPath(), "PhoneStatusTray_err.log");
                File.AppendAllText(p, DateTime.Now.ToString("s") + " " + Convert.ToString(ex) + Environment.NewLine);
            }
            catch { }
        }
    }
}
