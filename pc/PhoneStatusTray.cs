using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Net;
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
        public int x = int.MinValue;
        public int y = int.MinValue;
        public bool hasPosition = false;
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

    public class LiteDropPhoneInfo
    {
        public string ip = "";
        public string name = "";
        public int port = 53318;
    }

    public class LiteDropStateResp
    {
        public bool ok = false;
        public bool phoneOnline = false;
        public LiteDropPhoneInfo phone = null;
    }

    public class LiteDropApiResp
    {
        public bool ok = false;
        public string error = "";
        public string locationLabel = "";
    }

    public enum CapsuleFlashMode
    {
        None = 0,
        Success = 1,
        Error = 2
    }

    public class CapsuleForm : Form
    {
        private ConnState _adbState = ConnState.Disconnected;
        private bool _litedropOnline = false;
        private string _labelText = "手机未连接";
        private bool _dragging = false;
        private bool _moved = false;
        private bool _isDragHover = false;
        private bool _transferActive = false;
        private int _transferPercent = 0;
        private string _transferText = "";
        private CapsuleFlashMode _flashMode = CapsuleFlashMode.None;
        private string _flashText = "";
        private float _scale = 1.0f;
        private Point _dragStartMouse;
        private Point _dragStartForm;
        private readonly Action _onDoubleClick;
        private readonly Action<Point> _onMoved;
        private readonly Action<string[]> _onFilesDropped;
        private readonly System.Windows.Forms.Timer _flashTimer;

        protected override CreateParams CreateParams
        {
            get
            {
                CreateParams cp = base.CreateParams;
                cp.ExStyle |= 0x00000080; // WS_EX_TOOLWINDOW: hide from Alt+Tab
                return cp;
            }
        }

        public CapsuleForm(ContextMenuStrip menu, Action onDoubleClick, Action<Point> onMoved, Action<string[]> onFilesDropped)
        {
            _onDoubleClick = onDoubleClick;
            _onMoved = onMoved;
            _onFilesDropped = onFilesDropped;

            Text = "手机连接状态";
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.Manual;
            ShowInTaskbar = false;
            TopMost = true;
            DoubleBuffered = true;
            AllowDrop = true;
            using (Graphics g = CreateGraphics())
            {
                _scale = Math.Max(1.0f, g.DpiX / 96f);
            }
            Width = (int)(214 * _scale);
            Height = (int)(36 * _scale);
            Opacity = 0.93;
            BackColor = Color.FromArgb(28, 28, 30);
            ContextMenuStrip = menu;

            _flashTimer = new System.Windows.Forms.Timer { Interval = 2400 };
            _flashTimer.Tick += delegate
            {
                _flashTimer.Stop();
                _flashMode = CapsuleFlashMode.None;
                _flashText = "";
                Invalidate();
            };

            UpdateRoundedRegion();
        }

        public float DpiScale
        {
            get { return _scale; }
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing)
            {
                _flashTimer.Stop();
                _flashTimer.Dispose();
            }
            base.Dispose(disposing);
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
                Region oldRegion = Region;
                Region = new Region(path);
                if (oldRegion != null)
                {
                    oldRegion.Dispose();
                }
            }
        }

        public void SetDualStatus(ConnState adbState, bool litedropOnline, string model)
        {
            _adbState = adbState;
            _litedropOnline = litedropOnline;

            bool adbOnline = (adbState == ConnState.ConnectedWifi || adbState == ConnState.ConnectedUsb);
            if (litedropOnline && adbOnline)
            {
                _labelText = "已连接 · 传/投就绪";
            }
            else if (litedropOnline)
            {
                _labelText = "轻传在线 · 拖入秒传";
            }
            else if (adbState == ConnState.ConnectedWifi)
            {
                _labelText = "投屏在线 · 无线";
            }
            else if (adbState == ConnState.ConnectedUsb)
            {
                _labelText = "投屏在线 · 有线";
            }
            else if (adbState == ConnState.Connecting)
            {
                _labelText = "正在连接手机...";
            }
            else
            {
                _labelText = "手机未连接";
            }
            Invalidate();
        }

        public void SetTransferProgress(bool active, int percent, string text)
        {
            _transferActive = active;
            _transferPercent = Math.Max(0, Math.Min(100, percent));
            _transferText = text ?? "";
            if (active)
            {
                _flashTimer.Stop();
                _flashMode = CapsuleFlashMode.None;
                _flashText = "";
            }
            Invalidate();
        }

        public void ShowFlash(CapsuleFlashMode mode, string text, int durationMs)
        {
            _flashTimer.Stop();
            _flashMode = mode;
            _flashText = text ?? "";
            _flashTimer.Interval = Math.Max(1000, durationMs);
            _flashTimer.Start();
            Invalidate();
        }

        protected override void OnDragEnter(DragEventArgs drgevent)
        {
            base.OnDragEnter(drgevent);
            if (drgevent.Data != null && drgevent.Data.GetDataPresent(DataFormats.FileDrop))
            {
                drgevent.Effect = DragDropEffects.Copy;
                _isDragHover = true;
                Invalidate();
            }
            else
            {
                drgevent.Effect = DragDropEffects.None;
            }
        }

        protected override void OnDragLeave(EventArgs e)
        {
            base.OnDragLeave(e);
            if (_isDragHover)
            {
                _isDragHover = false;
                Invalidate();
            }
        }

        protected override void OnDragDrop(DragEventArgs drgevent)
        {
            base.OnDragDrop(drgevent);
            _isDragHover = false;
            Invalidate();
            if (drgevent.Data != null && drgevent.Data.GetDataPresent(DataFormats.FileDrop))
            {
                string[] dropped = drgevent.Data.GetData(DataFormats.FileDrop) as string[];
                if (dropped != null && dropped.Length > 0 && _onFilesDropped != null)
                {
                    _onFilesDropped(dropped);
                }
            }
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

            Color bgColor = Color.FromArgb(28, 28, 30);
            Color borderColor = Color.FromArgb(72, 255, 255, 255);
            float borderWidth = 1f;
            Color dotColor = Color.FromArgb(142, 142, 147);
            bool glow = false;
            string displayText = _labelText;

            bool isConnected = _litedropOnline || _adbState == ConnState.ConnectedWifi || _adbState == ConnState.ConnectedUsb;

            if (_isDragHover)
            {
                bgColor = Color.FromArgb(24, 44, 72);
                borderColor = Color.FromArgb(230, 10, 132, 255);
                borderWidth = 1.8f;
                dotColor = Color.FromArgb(10, 132, 255);
                glow = true;
                displayText = "松手秒发手机";
            }
            else if (_transferActive)
            {
                bgColor = Color.FromArgb(28, 34, 44);
                borderColor = Color.FromArgb(170, 10, 132, 255);
                borderWidth = 1.4f;
                dotColor = Color.FromArgb(10, 132, 255);
                glow = true;
                displayText = string.IsNullOrEmpty(_transferText)
                    ? string.Format("发送中 {0}%", _transferPercent)
                    : _transferText;
            }
            else if (_flashMode == CapsuleFlashMode.Success)
            {
                bgColor = Color.FromArgb(22, 52, 34);
                borderColor = Color.FromArgb(220, 48, 209, 88);
                borderWidth = 1.6f;
                dotColor = Color.FromArgb(48, 209, 88);
                glow = true;
                displayText = string.IsNullOrEmpty(_flashText) ? "已发送至手机" : _flashText;
            }
            else if (_flashMode == CapsuleFlashMode.Error)
            {
                bgColor = Color.FromArgb(56, 26, 26);
                borderColor = Color.FromArgb(220, 255, 69, 58);
                borderWidth = 1.6f;
                dotColor = Color.FromArgb(255, 69, 58);
                glow = true;
                displayText = string.IsNullOrEmpty(_flashText) ? "发送失败" : _flashText;
            }
            else if (isConnected)
            {
                dotColor = Color.FromArgb(48, 209, 88);
                glow = true;
            }
            else if (_adbState == ConnState.Connecting)
            {
                dotColor = Color.FromArgb(10, 132, 255);
            }

            Rectangle rect = new Rectangle(0, 0, Width - 1, Height - 1);
            using (GraphicsPath borderPath = CreateRoundRect(rect, (Height - 1) / 2))
            {
                using (SolidBrush bgBrush = new SolidBrush(bgColor))
                {
                    g.FillPath(bgBrush, borderPath);
                }

                if (_transferActive && _transferPercent > 0)
                {
                    GraphicsState savedState = g.Save();
                    g.SetClip(borderPath);
                    int fillW = (int)(Width * (_transferPercent / 100.0));
                    using (SolidBrush progBrush = new SolidBrush(Color.FromArgb(56, 10, 132, 255)))
                    {
                        g.FillRectangle(progBrush, 0, 0, fillW, Height);
                    }
                    int barH = Math.Max(2, (int)(3 * _scale));
                    using (SolidBrush barBrush = new SolidBrush(Color.FromArgb(220, 10, 132, 255)))
                    {
                        g.FillRectangle(barBrush, 0, Height - barH, fillW, barH);
                    }
                    g.Restore(savedState);
                }

                using (Pen borderPen = new Pen(borderColor, borderWidth))
                {
                    g.DrawPath(borderPen, borderPath);
                }
            }

            int dotSize = (int)(10 * _scale);
            int dotX = (int)(14 * _scale);
            int dotY = (Height - dotSize) / 2;

            if (glow)
            {
                using (SolidBrush glowBrush = new SolidBrush(Color.FromArgb(72, dotColor)))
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
                sf.FormatFlags = StringFormatFlags.NoWrap;
                g.DrawString(displayText, font, textBrush, textRect, sf);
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
        private static readonly string BASE_DIR = AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\', '/');
        private static readonly string SETTINGS_PATH = Path.Combine(BASE_DIR, "tray-settings.json");
        private static readonly string LAST_PHONE_PATH = Path.Combine(BASE_DIR, "last-phone.json");
        private static readonly string LAUNCH_VBS = Path.Combine(BASE_DIR, "launch.vbs");
        private static readonly string LAUNCH_PS1 = Path.Combine(BASE_DIR, "launch.ps1");
        private const string LITEDROP_STATE_URL = "http://127.0.0.1:19876/api/state";
        private const string LITEDROP_SEND_URL = "http://127.0.0.1:19876/api/send-file";
        private const int ADB_PORT = 5555;

        private readonly string _adbPath;
        private string _scrcpyExe;
        private readonly JavaScriptSerializer _json = new JavaScriptSerializer();

        private readonly NotifyIcon _trayIcon;
        private readonly ContextMenuStrip _menu;
        private readonly ToolStripMenuItem _miLiteDropStatus;
        private readonly ToolStripMenuItem _miAdbStatus;
        private readonly ToolStripMenuItem _miToggleCapsule;
        private readonly CapsuleForm _capsule;
        private readonly System.Windows.Forms.Timer _pollTimer;
        private readonly System.Windows.Forms.Timer _autoReconnectTimer;
        private readonly System.Windows.Forms.Timer _clickTimer;
        private readonly System.Windows.Forms.Timer _memTrimTimer;

        private TraySettings _settings;
        private ConnState _currentState = ConnState.Disconnected;
        private string _currentModel = "";
        private string _currentSerial = "";
        private bool _litedropOnline = false;
        private string _litedropPhoneName = "";
        private string _litedropPhoneIp = "";
        private int _isChecking = 0;
        private int _isReconnecting = 0;
        private int _isEnablingTcpip = 0;
        private readonly object _usbTcpipLock = new object();
        private readonly HashSet<string> _usbTcpipEnabledSerials = new HashSet<string>();
        private readonly object _dropQueueLock = new object();
        private readonly Queue<string> _dropFileQueue = new Queue<string>();
        private bool _isDropUploading = false;
        private Icon _currentTrayIconHandle = null;
        private string _lastSavedTarget = "";

        [DllImport("user32.dll", SetLastError = true)]
        private static extern bool DestroyIcon(IntPtr hIcon);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool SetProcessWorkingSetSize(IntPtr hProcess, IntPtr minSize, IntPtr maxSize);

        private static void TrimMemory()
        {
            try
            {
                GC.Collect(GC.MaxGeneration, GCCollectionMode.Optimized, false);
                using (Process p = Process.GetCurrentProcess())
                {
                    SetProcessWorkingSetSize(p.Handle, (IntPtr)(-1), (IntPtr)(-1));
                }
            }
            catch { }
        }

        public TrayContext()
        {
            _adbPath = ResolveAdbPath();
            _scrcpyExe = ResolveScrcpyPath();

            _settings = LoadSettings();

            _menu = new ContextMenuStrip();
            _miLiteDropStatus = new ToolStripMenuItem("轻传：正在检测...") { Enabled = false };
            _miAdbStatus = new ToolStripMenuItem("投屏/ADB：正在检测...") { Enabled = false };
            ToolStripMenuItem miOpenTransfer = new ToolStripMenuItem("打开轻传", null, delegate { OpenTransferWeb(); });
            ToolStripMenuItem miOpenScrcpy = new ToolStripMenuItem("打开手机投屏", null, delegate { OpenScrcpy(); });
            ToolStripMenuItem miReconnect = new ToolStripMenuItem("立即重连手机", null, delegate { TriggerManualReconnect(); });
            _miToggleCapsule = new ToolStripMenuItem("显示桌面小胶囊", null, delegate { ToggleCapsule(); });
            _miToggleCapsule.Checked = _settings.showCapsule;
            ToolStripMenuItem miResetPos = new ToolStripMenuItem("重置胶囊位置", null, delegate { ResetCapsulePosition(); });
            ToolStripMenuItem miExit = new ToolStripMenuItem("退出", null, delegate { ExitApp(); });

            _menu.Items.Add(_miLiteDropStatus);
            _menu.Items.Add(_miAdbStatus);
            _menu.Items.Add(new ToolStripSeparator());
            _menu.Items.Add(miOpenTransfer);
            _menu.Items.Add(miOpenScrcpy);
            _menu.Items.Add(miReconnect);
            _menu.Items.Add(new ToolStripSeparator());
            _menu.Items.Add(_miToggleCapsule);
            _menu.Items.Add(miResetPos);
            _menu.Items.Add(new ToolStripSeparator());
            _menu.Items.Add(miExit);

            _capsule = new CapsuleForm(_menu, OpenTransferWeb, OnCapsuleMoved, OnCapsuleFilesDropped);
            ApplyCapsulePosition();
            if (_settings.showCapsule)
            {
                _capsule.Show();
                _capsule.BringToFront();
            }

            _trayIcon = new NotifyIcon();
            _trayIcon.ContextMenuStrip = _menu;
            UpdateVisuals(ConnState.Disconnected, "", "", false, "", "");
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

            _memTrimTimer = new System.Windows.Forms.Timer { Interval = 60000 };
            _memTrimTimer.Tick += delegate { TrimMemory(); };
            _memTrimTimer.Start();

            // Initial check + quick auto-reconnect on startup + ensure LiteDrop receiver running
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
                LiteDropStateResp gd = FetchLiteDropState();
                bool gdOnline = (gd != null && gd.phoneOnline);
                string gdName = (gdOnline && gd.phone != null) ? (gd.phone.name ?? "") : "";
                string gdIp = (gdOnline && gd.phone != null) ? (gd.phone.ip ?? "") : "";
                SafeUi(delegate { UpdateVisuals(snap.State, snap.Model, snap.Serial, gdOnline, gdName, gdIp); });
                if (snap.State == ConnState.Disconnected)
                {
                    await Task.Delay(1500);
                    SilentAutoReconnectAsync();
                }
                await Task.Delay(2500);
                TrimMemory();
            });
        }

        private static string FindWinGetScrcpyTool(string exeName)
        {
            try
            {
                string localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
                if (!string.IsNullOrEmpty(localAppData))
                {
                    string linkPath = Path.Combine(localAppData, @"Microsoft\WinGet\Links\" + exeName);
                    if (File.Exists(linkPath)) return linkPath;

                    string pkgRoot = Path.Combine(localAppData, @"Microsoft\WinGet\Packages");
                    if (Directory.Exists(pkgRoot))
                    {
                        string[] pkgDirs = Directory.GetDirectories(pkgRoot, "Genymobile.scrcpy_*");
                        Array.Sort(pkgDirs, StringComparer.OrdinalIgnoreCase);
                        Array.Reverse(pkgDirs);
                        foreach (string pkgDir in pkgDirs)
                        {
                            string direct = Path.Combine(pkgDir, exeName);
                            if (File.Exists(direct)) return direct;

                            string[] subDirs = Directory.GetDirectories(pkgDir);
                            Array.Sort(subDirs, StringComparer.OrdinalIgnoreCase);
                            Array.Reverse(subDirs);
                            foreach (string sub in subDirs)
                            {
                                string nested = Path.Combine(sub, exeName);
                                if (File.Exists(nested)) return nested;
                            }
                        }
                    }
                }
            }
            catch { }

            try
            {
                string pathEnv = Environment.GetEnvironmentVariable("PATH") ?? "";
                foreach (string rawDir in pathEnv.Split(Path.PathSeparator))
                {
                    string dir = (rawDir ?? "").Trim().Trim('"');
                    if (string.IsNullOrEmpty(dir)) continue;
                    string candidate = Path.Combine(dir, exeName);
                    if (File.Exists(candidate)) return candidate;
                }
            }
            catch { }

            return "";
        }

        private string ResolveScrcpyPath()
        {
            return FindWinGetScrcpyTool("scrcpy.exe");
        }

        private string ResolveAdbPath()
        {
            string[] envNames = new string[] { "ANDROID_HOME", "ANDROID_SDK_ROOT" };
            foreach (string envName in envNames)
            {
                string sdk = Environment.GetEnvironmentVariable(envName);
                if (!string.IsNullOrEmpty(sdk))
                {
                    string cand = Path.Combine(sdk, "platform-tools", "adb.exe");
                    if (File.Exists(cand)) return cand;
                }
            }
            string fromWinGet = FindWinGetScrcpyTool("adb.exe");
            return string.IsNullOrEmpty(fromWinGet) ? "adb.exe" : fromWinGet;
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

            bool hasSaved = _settings.hasPosition ||
                (_settings.x != int.MinValue && _settings.y != int.MinValue && !(_settings.x == -1 && _settings.y == -1));

            if (hasSaved)
            {
                Rectangle savedRect = new Rectangle(_settings.x, _settings.y, _capsule.Width, _capsule.Height);
                bool visibleOnAny = false;
                foreach (Screen scr in Screen.AllScreens)
                {
                    Rectangle inter = Rectangle.Intersect(scr.WorkingArea, savedRect);
                    if (inter.Width >= 24 && inter.Height >= 16)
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
            _settings.x = int.MinValue;
            _settings.y = int.MinValue;
            _settings.hasPosition = false;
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
            _settings.hasPosition = true;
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
            UpdateVisuals(state, model, serial, _litedropOnline, _litedropPhoneName, _litedropPhoneIp);
        }

        private void UpdateVisuals(ConnState state, string model, string serial, bool litedropOnline, string litedropPhoneName, string litedropPhoneIp)
        {
            _currentState = state;
            _currentModel = model ?? "";
            _currentSerial = serial ?? "";
            _litedropOnline = litedropOnline;
            _litedropPhoneName = litedropPhoneName ?? "";
            _litedropPhoneIp = litedropPhoneIp ?? "";

            string gdMenuText;
            if (_litedropOnline)
            {
                string gdLabel = !string.IsNullOrEmpty(_litedropPhoneName) ? _litedropPhoneName : "手机";
                gdMenuText = string.IsNullOrEmpty(_litedropPhoneIp)
                    ? string.Format("轻传：在线 ({0})", gdLabel)
                    : string.Format("轻传：在线 ({0} · {1})", gdLabel, _litedropPhoneIp);
            }
            else
            {
                gdMenuText = "轻传：离线";
            }

            string adbMenuText;
            string adbShort;
            if (state == ConnState.ConnectedWifi)
            {
                string disp = string.IsNullOrEmpty(_currentModel) ? _currentSerial : _currentModel;
                adbMenuText = string.Format("投屏/ADB：无线已连 ({0})", disp);
                adbShort = "无线";
            }
            else if (state == ConnState.ConnectedUsb)
            {
                string disp = string.IsNullOrEmpty(_currentModel) ? _currentSerial : _currentModel;
                adbMenuText = string.Format("投屏/ADB：有线已连 ({0})", disp);
                adbShort = "有线";
            }
            else if (state == ConnState.Connecting)
            {
                adbMenuText = "投屏/ADB：正在连接...";
                adbShort = "连接中";
            }
            else
            {
                adbMenuText = "投屏/ADB：未连接";
                adbShort = "未连";
            }

            string tip = string.Format("轻传:{0} | 投屏:{1}", _litedropOnline ? "在线" : "离线", adbShort);
            if (_litedropOnline && !string.IsNullOrEmpty(_litedropPhoneIp))
            {
                tip = tip + "\n" + _litedropPhoneIp;
            }

            _miLiteDropStatus.Text = gdMenuText;
            _miAdbStatus.Text = adbMenuText;
            _trayIcon.Text = tip.Length > 63 ? tip.Substring(0, 63) : tip;
            _capsule.SetDualStatus(state, _litedropOnline, _currentModel);

            ConnState effectiveIconState = state;
            if (_litedropOnline && state != ConnState.ConnectedWifi && state != ConnState.ConnectedUsb)
            {
                effectiveIconState = ConnState.ConnectedWifi;
            }

            Icon nextIcon = CreateTrayIcon(effectiveIconState);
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
                    StandardOutputEncoding = Encoding.UTF8,
                    StandardErrorEncoding = Encoding.UTF8
                };
                using (Process proc = Process.Start(psi))
                {
                    if (proc == null) return "";

                    StringBuilder outSb = new StringBuilder();
                    object outLock = new object();
                    using (ManualResetEventSlim outDone = new ManualResetEventSlim(false))
                    using (ManualResetEventSlim errDone = new ManualResetEventSlim(false))
                    {
                        proc.OutputDataReceived += delegate(object sender, DataReceivedEventArgs e)
                        {
                            if (e.Data == null)
                            {
                                outDone.Set();
                            }
                            else
                            {
                                lock (outLock)
                                {
                                    outSb.AppendLine(e.Data);
                                }
                            }
                        };
                        proc.ErrorDataReceived += delegate(object sender, DataReceivedEventArgs e)
                        {
                            if (e.Data == null)
                            {
                                errDone.Set();
                            }
                        };

                        proc.BeginOutputReadLine();
                        proc.BeginErrorReadLine();

                        bool exited = proc.WaitForExit(timeoutMs);
                        if (!exited)
                        {
                            try { proc.Kill(); } catch { }
                            try { proc.WaitForExit(1000); } catch { }
                        }
                        else
                        {
                            outDone.Wait(500);
                            errDone.Wait(500);
                        }
                    }

                    lock (outLock)
                    {
                        return outSb.ToString();
                    }
                }
            }
            catch
            {
                return "";
            }
        }

        private LiteDropStateResp FetchLiteDropState()
        {
            try
            {
                HttpWebRequest req = (HttpWebRequest)WebRequest.Create(LITEDROP_STATE_URL);
                req.Method = "GET";
                req.Proxy = null;
                req.Timeout = 1500;
                req.ReadWriteTimeout = 1500;
                req.KeepAlive = false;
                using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                using (Stream st = resp.GetResponseStream())
                using (StreamReader sr = new StreamReader(st, Encoding.UTF8))
                {
                    string body = sr.ReadToEnd();
                    JavaScriptSerializer ser = new JavaScriptSerializer();
                    return ser.Deserialize<LiteDropStateResp>(body);
                }
            }
            catch
            {
                return null;
            }
        }

        private static void CollectDroppedFiles(string[] rawPaths, List<string> result)
        {
            if (rawPaths == null) return;
            foreach (string raw in rawPaths)
            {
                if (string.IsNullOrEmpty(raw)) continue;
                try
                {
                    if (File.Exists(raw))
                    {
                        result.Add(raw);
                    }
                    else if (Directory.Exists(raw))
                    {
                        CollectDirectoryFiles(raw, result);
                    }
                }
                catch { }
            }
        }

        private static void CollectDirectoryFiles(string dir, List<string> result)
        {
            try
            {
                foreach (string f in Directory.GetFiles(dir))
                {
                    result.Add(f);
                }
            }
            catch { }

            try
            {
                foreach (string sub in Directory.GetDirectories(dir))
                {
                    CollectDirectoryFiles(sub, result);
                }
            }
            catch { }
        }

        private void OnCapsuleFilesDropped(string[] droppedPaths)
        {
            List<string> files = new List<string>();
            CollectDroppedFiles(droppedPaths, files);
            if (files.Count == 0)
            {
                SafeUi(delegate
                {
                    _capsule.ShowFlash(CapsuleFlashMode.Error, "未发现可发文件", 2000);
                });
                return;
            }

            bool startWorker = false;
            lock (_dropQueueLock)
            {
                foreach (string f in files)
                {
                    _dropFileQueue.Enqueue(f);
                }
                if (!_isDropUploading)
                {
                    _isDropUploading = true;
                    startWorker = true;
                }
            }

            if (startWorker)
            {
                Task.Run(delegate { ProcessDropUploadQueue(); });
            }
        }

        private void ProcessDropUploadQueue()
        {
            int totalSent = 0;
            int totalFailed = 0;
            int batchTotal = 0;
            string lastError = "";

            try
            {
                while (true)
                {
                    string nextFile;
                    lock (_dropQueueLock)
                    {
                        if (_dropFileQueue.Count == 0)
                        {
                            _isDropUploading = false;
                            break;
                        }
                        int remaining = _dropFileQueue.Count;
                        if (batchTotal < totalSent + totalFailed + remaining)
                        {
                            batchTotal = totalSent + totalFailed + remaining;
                        }
                        nextFile = _dropFileQueue.Dequeue();
                    }

                    int currentIndex = totalSent + totalFailed + 1;
                    string err;
                    bool ok = UploadSingleFileToLiteDrop(nextFile, currentIndex, batchTotal, out err);
                    if (ok)
                    {
                        totalSent += 1;
                    }
                    else
                    {
                        totalFailed += 1;
                        if (!string.IsNullOrEmpty(err)) lastError = err;
                    }
                }
            }
            catch (Exception ex)
            {
                lock (_dropQueueLock)
                {
                    _isDropUploading = false;
                }
                totalFailed += 1;
                lastError = ex.Message;
            }

            LiteDropStateResp gd = FetchLiteDropState();
            bool gdOnline = (gd != null && gd.phoneOnline);
            string gdName = (gdOnline && gd.phone != null) ? (gd.phone.name ?? "") : "";
            string gdIp = (gdOnline && gd.phone != null) ? (gd.phone.ip ?? "") : "";

            SafeUi(delegate
            {
                _capsule.SetTransferProgress(false, 0, "");
                UpdateVisuals(_currentState, _currentModel, _currentSerial, gdOnline, gdName, gdIp);

                if (totalFailed == 0 && totalSent > 0)
                {
                    string msg = totalSent == 1 ? "已发送至手机" : string.Format("已发送 {0} 个文件", totalSent);
                    _capsule.ShowFlash(CapsuleFlashMode.Success, msg, 2200);
                }
                else
                {
                    string shortErr = string.IsNullOrEmpty(lastError) ? "请确认手机已打开轻传" : lastError;
                    string capMsg = totalSent > 0
                        ? string.Format("成功{0} 失败{1}", totalSent, totalFailed)
                        : "发送失败";
                    _capsule.ShowFlash(CapsuleFlashMode.Error, capMsg, 2600);
                    try
                    {
                        _trayIcon.ShowBalloonTip(3200, "轻传发送失败", shortErr, ToolTipIcon.Warning);
                    }
                    catch { }
                }
            });
        }

        private bool UploadSingleFileToLiteDrop(string filePath, int index, int total, out string errorMsg)
        {
            errorMsg = "";
            try
            {
                FileInfo fi = new FileInfo(filePath);
                if (!fi.Exists)
                {
                    errorMsg = "文件不存在";
                    return false;
                }

                HttpWebRequest req = (HttpWebRequest)WebRequest.Create(LITEDROP_SEND_URL);
                req.Method = "POST";
                req.Proxy = null;
                req.AllowWriteStreamBuffering = false;
                req.SendChunked = false;
                req.ContentLength = fi.Length;
                req.ContentType = "application/octet-stream";
                req.Timeout = 180000;
                req.ReadWriteTimeout = 180000;
                req.KeepAlive = false;
                req.Headers["X-File-Name"] = Uri.EscapeDataString(fi.Name);

                string prefix = total > 1 ? string.Format("发 {0}/{1} · ", index, total) : "发送中 ";
                SafeUi(delegate { _capsule.SetTransferProgress(true, 0, prefix + "0%"); });

                long totalBytes = fi.Length;
                long sentBytes = 0;
                int lastPct = -1;
                long lastTick = Environment.TickCount;

                using (FileStream fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
                using (Stream reqStream = req.GetRequestStream())
                {
                    byte[] buffer = new byte[65536];
                    int read;
                    while ((read = fs.Read(buffer, 0, buffer.Length)) > 0)
                    {
                        reqStream.Write(buffer, 0, read);
                        sentBytes += read;
                        int pct = totalBytes > 0 ? (int)Math.Min(99, (sentBytes * 100L) / totalBytes) : 99;
                        long nowTick = Environment.TickCount;
                        if (pct != lastPct && (nowTick - lastTick >= 80 || pct >= 99))
                        {
                            lastPct = pct;
                            lastTick = nowTick;
                            int capPct = pct;
                            string capTxt = prefix + capPct + "%";
                            SafeUi(delegate { _capsule.SetTransferProgress(true, capPct, capTxt); });
                        }
                    }
                    reqStream.Flush();
                }

                using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                using (Stream rs = resp.GetResponseStream())
                using (StreamReader sr = new StreamReader(rs, Encoding.UTF8))
                {
                    string body = sr.ReadToEnd();
                    JavaScriptSerializer ser = new JavaScriptSerializer();
                    LiteDropApiResp parsed = ser.Deserialize<LiteDropApiResp>(body);
                    if (resp.StatusCode == HttpStatusCode.OK && parsed != null && parsed.ok)
                    {
                        SafeUi(delegate { _capsule.SetTransferProgress(true, 100, prefix + "100%"); });
                        return true;
                    }
                    errorMsg = (parsed != null && !string.IsNullOrEmpty(parsed.error)) ? parsed.error : "手机接收失败";
                    return false;
                }
            }
            catch (WebException wex)
            {
                try
                {
                    if (wex.Response != null)
                    {
                        using (Stream rs = wex.Response.GetResponseStream())
                        using (StreamReader sr = new StreamReader(rs, Encoding.UTF8))
                        {
                            string body = sr.ReadToEnd();
                            JavaScriptSerializer ser = new JavaScriptSerializer();
                            LiteDropApiResp parsed = ser.Deserialize<LiteDropApiResp>(body);
                            if (parsed != null && !string.IsNullOrEmpty(parsed.error))
                            {
                                errorMsg = parsed.error;
                                return false;
                            }
                        }
                    }
                }
                catch { }
                errorMsg = "无法连接本机轻传服务（请确认服务运行中）";
                return false;
            }
            catch (Exception ex)
            {
                errorMsg = ex.Message;
                return false;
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
                    LiteDropStateResp gd = FetchLiteDropState();
                    bool gdOnline = (gd != null && gd.phoneOnline);
                    string gdName = (gdOnline && gd.phone != null) ? (gd.phone.name ?? "") : "";
                    string gdIp = (gdOnline && gd.phone != null) ? (gd.phone.ip ?? "") : "";

                    if (Volatile.Read(ref _isReconnecting) == 1)
                    {
                        SafeUi(delegate { UpdateVisuals(_currentState, _currentModel, _currentSerial, gdOnline, gdName, gdIp); });
                        return;
                    }

                    StatusSnapshot snap = CheckAdbDevices();
                    SafeUi(delegate { UpdateVisuals(snap.State, snap.Model, snap.Serial, gdOnline, gdName, gdIp); });

                    if (snap.State == ConnState.Disconnected)
                    {
                        lock (_usbTcpipLock)
                        {
                            _usbTcpipEnabledSerials.Clear();
                        }
                    }
                    else if (snap.State == ConnState.ConnectedUsb && !string.IsNullOrEmpty(snap.Serial))
                    {
                        EnsureTcpipFromUsbAsync(snap.Serial);
                    }
                }
                finally
                {
                    Interlocked.Exchange(ref _isChecking, 0);
                }
            });
        }

        private void EnsureTcpipFromUsbAsync(string usbSerial)
        {
            lock (_usbTcpipLock)
            {
                if (_usbTcpipEnabledSerials.Contains(usbSerial)) return;
            }
            if (Interlocked.CompareExchange(ref _isEnablingTcpip, 1, 0) != 0) return;

            Task.Run(delegate
            {
                try
                {
                    // Re-check inside task in case WiFi already came up
                    StatusSnapshot cur = CheckAdbDevices();
                    if (cur.State == ConnState.ConnectedWifi) return;

                    lock (_usbTcpipLock)
                    {
                        _usbTcpipEnabledSerials.Add(usbSerial);
                    }

                    RunProcessCapture(_adbPath, "-s " + usbSerial + " tcpip " + ADB_PORT, 6000);
                    Thread.Sleep(1800);
                    SilentAutoReconnectAsync();
                }
                catch { }
                finally
                {
                    Interlocked.Exchange(ref _isEnablingTcpip, 0);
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

                    // 1. Active LiteDrop phone IP + hotspot default gateways + remembered last IP
                    List<string> candidates = new List<string>();
                    HashSet<string> seen = new HashSet<string>();

                    if (!string.IsNullOrEmpty(_litedropPhoneIp) && Regex.IsMatch(_litedropPhoneIp, @"^(\d{1,3}\.){3}\d{1,3}$"))
                    {
                        string gt = _litedropPhoneIp + ":" + ADB_PORT;
                        if (seen.Add(gt)) candidates.Add(gt);
                    }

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
            SilentAutoReconnectAsync();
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
                if (string.IsNullOrEmpty(_scrcpyExe) || !File.Exists(_scrcpyExe))
                {
                    _scrcpyExe = ResolveScrcpyPath();
                }
                if (!string.IsNullOrEmpty(_scrcpyExe) && File.Exists(_scrcpyExe))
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
                _memTrimTimer.Stop();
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
