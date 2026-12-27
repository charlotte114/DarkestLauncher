"""离线统计点击启动到各日志事件的累计毫秒数，输出以制表符分隔。

在项目根目录运行，可传同一设备的多份 UTF-8 日志，也可传合并后的文本。
    py -3 tools/startup_timing.py ddlauncher.log crash/live-nx.log
    python3 tools/startup_timing.py base2.txt base3.txt

请求和 onStart 直接取自 [launch] 的单调时钟计时。其余列用 onStart 日志时间
倒推点击时间，按游戏 PID 匹配随后 120 秒内的 logcat 记录，系统调时会影响结果。
音频 1、2 为前两条 Audio_LoadBankFiles 日志。缺失记为 -，这些事件均不能
确定标题页何时可交互。live-nx.log 会在下一次启动时覆盖，请及时保存。
"""

import argparse
import re
from collections import defaultdict
from datetime import datetime, timedelta
from pathlib import Path

STAMP = r"\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}"
LAUNCH = re.compile(
    rf"(\d{{4}}-{STAMP}) (\d+)/\d+ I \[launch\] 点击至\s*"
    r"(发出启动请求|NxActivity\.onStart) (\d+)ms"
)
EVENT = re.compile(
    rf"^({STAMP})\s+\w/dd(?:-game)?\s*\(\s*(\d+)\):\s*"
    r"(nx: created|nx: started true|Audio_LoadBankFiles|nx: saves: commit save)\b"
)
MS = timedelta(milliseconds=1)


def timings(lines):
    requests, starts = {}, {}
    events = defaultdict(set)
    for line in lines:
        if match := LAUNCH.search(line):
            stamp, pid, stage, duration = match.groups()
            click = datetime.fromisoformat(stamp) - int(duration) * MS
            if stage == "发出启动请求":
                requests[click] = duration
            else:
                starts[click] = (pid, duration)
        elif match := EVENT.match(line):
            stamp, pid, stage = match.groups()
            events[pid].add((stamp, stage))

    # 两个进程各自读钟再写日志，反推的点击时刻可能相差几毫秒。
    rows = {}
    for click in sorted(starts):
        nearest = min(requests, key=lambda t: abs(t - click), default=None)
        if nearest and abs(nearest - click) <= 100 * MS:
            rows[click] = requests.pop(nearest)
        else:
            rows[click] = "-"
    rows.update(requests)

    clicks = sorted(rows)
    for index, click in enumerate(clicks):
        pid, on_start = starts.get(click, ("-", "-"))
        end = click + timedelta(seconds=120)
        if index + 1 < len(clicks):
            end = min(end, clicks[index + 1])
        found = defaultdict(list)
        for stamp, stage in events[pid]:
            # logcat -v time 不带年份，允许启动跨年。
            year = click.year + int(click.month == 12 and stamp.startswith("01-"))
            try:
                time = datetime.fromisoformat(f"{year}-{stamp}")
            except ValueError:
                continue
            if click <= time < end:
                found[stage].append((time - click) // MS)
        audio = sorted(found["Audio_LoadBankFiles"]) + ["-", "-"]
        yield (click.isoformat(" ", "milliseconds"), pid, rows[click], on_start,
               min(found["nx: created"], default="-"),
               min(found["nx: started true"], default="-"), *audio[:2],
               min(found["nx: saves: commit save"], default="-"))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("logs", type=Path, nargs="+", help="同一设备的启动器日志和游戏日志")
    args = parser.parse_args()

    def lines():
        for path in args.logs:
            with path.open(encoding="utf-8-sig", errors="replace") as file:
                yield from file

    try:
        rows = list(timings(lines()))
    except OSError as error:
        parser.error(str(error))
    if not rows:
        parser.error("缺少 [launch] 点击计时，请一并提供 ddlauncher.log")
    print("估算点击时间\t游戏PID\t请求ms\tonStart_ms\tcreated_ms\tstarted_true_ms\t音频1ms\t音频2ms\t首次存档ms")
    for row in rows:
        print(*row, sep="\t")


if __name__ == "__main__":
    main()
