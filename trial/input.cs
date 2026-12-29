using System;
using System.Runtime.InteropServices;

public struct P { public int X, Y; }

public static class U {
  [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
  [DllImport("user32.dll")] public static extern bool ClientToScreen(IntPtr h, ref P p);
  [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
  [DllImport("user32.dll")] public static extern void mouse_event(uint f, uint x, uint y, uint d, UIntPtr e);
  [DllImport("user32.dll")] public static extern void keybd_event(byte k, byte s, uint f, UIntPtr e);
  [DllImport("user32.dll")] public static extern uint MapVirtualKey(uint c, uint t);
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
  [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr h, IntPtr a, int x, int y, int w, int t, uint f);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern IntPtr FindWindow(string c, string t);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] public static extern bool GetCursorPos(out P p);
  public static string State() { P p; GetCursorPos(out p); return "cursor " + p.X + "," + p.Y + " window " + H + " foreground " + GetForegroundWindow(); }
  public static bool Find(string title) {
    H = FindWindow(null, title);
    return H != IntPtr.Zero && IsWindowVisible(H);
  }
  public static IntPtr H;
  public static void Move(int x, int y) {
    P p = new P(); p.X = x; p.Y = y;
    ClientToScreen(H, ref p);
    SetCursorPos(p.X, p.Y);
    mouse_event(1, 0, 0, 0, UIntPtr.Zero);
  }
  public static void Button(uint f) { mouse_event(f, 0, 0, 0, UIntPtr.Zero); }
  public static void Key(byte k, bool up) {
    keybd_event(k, (byte)MapVirtualKey(k, 0), (uint)((up ? 2 : 0) | (k == 0x26 ? 1 : 0)), UIntPtr.Zero);
  }
}
