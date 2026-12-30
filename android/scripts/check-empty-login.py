"""Check the Compose button, whose text may be a separate enabled accessibility node."""
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.mango.messenger.debug"


def disabled_button(root):
    parents = {child: node for node in root.iter() for child in node}
    for node in root.iter("node"):
        if node.get("package") != PACKAGE or "Войти" not in (node.get("text"), node.get("content-desc")):
            continue
        # Stop at the closest control. Never accept a disabled outer screen.
        while node is not None and node.get("package") == PACKAGE:
            if node.get("clickable") == "true" or node.get("class") == "android.widget.Button":
                return node.get("enabled") == "false"
            node = parents.get(node)
    return None


def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=15)


def main():
    if adb("shell", "getprop", "ro.kernel.qemu").strip() != b"1":
        raise SystemExit("Use a fresh test emulator")
    for _ in range(6):
        try:
            data = adb("exec-out", "uiautomator", "dump", "/dev/tty")
            end = data.index(b"</hierarchy>") + len(b"</hierarchy>")
            root = ET.fromstring(data[data.index(b"<hierarchy"):end])
        except (ValueError, ET.ParseError, subprocess.SubprocessError):
            time.sleep(1)
            continue
        result = disabled_button(root)
        if result is True:
            print("PASS empty form: login button disabled")
            return
        if result is False:
            raise SystemExit("Empty form permits login")
        time.sleep(1)
    raise SystemExit("Login button missing from Android accessibility tree")


if __name__ == "__main__":
    main()
