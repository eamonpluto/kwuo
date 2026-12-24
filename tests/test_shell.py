import os, pty, re, select, time, pathlib
root = pathlib.Path(__file__).parent
pid, fd = pty.fork()
if pid == 0:
    os.environ["KWUO_NONCE"] = "test123"
    os.execvp("bash", ["bash", "--rcfile", str(root.parent / "shell/kwuo.bash"), "-i"])
out = b""
def read(t=0.6):
    global out
    end = time.time() + t
    while time.time() < end:
        if select.select([fd], [], [], 0.05)[0]:
            try: out += os.read(fd, 4096)
            except OSError: return
read(1.5)
for line in ["true", "false", "", "cd /tmp", "exit"]:
    os.write(fd, (line + "\n").encode()); read()
(root / "fixtures/session.bin").write_bytes(out)
codes = re.findall(rb"\x1b\]133;D;(\d+);k=test123\x07", out)
starts = out.count(b"\x1b]133;C;k=test123\x07")
assert codes == [b"0", b"1", b"0"], codes
assert starts == 4, starts
print("PASS")
