"""Run the paired-output experiment on one explicitly selected physical device."""
import argparse
import json
import hashlib
import subprocess
from pathlib import Path

parser=argparse.ArgumentParser()
parser.add_argument('--serial',required=True)
parser.add_argument('--repeats',type=int,default=2)
parser.add_argument('--seconds',type=int,default=12)
parser.add_argument('--level',type=int,default=6)
parser.add_argument('--scenes',nargs='+',default=['images','list','animation'])
parser.add_argument('--modes',nargs='+',default=['none','reference','paired'])
parser.add_argument('--root',type=Path,default=Path('build/visual-live'))
parser.add_argument('--perfetto',action='store_true',help='Separate diagnostic runs; do not mix with untraced timings')
parser.add_argument('--apk-dir',type=Path,help='Use a preserved baseline APK pair')
args=parser.parse_args()
root=args.root; root.mkdir(parents=True,exist_ok=True)
adb=['adb','-s',args.serial]
package='fun.abbas.replay.glidetest'
apks=['AndroidSessionReplay/app/build/outputs/apk/debug/app-debug.apk','AndroidSessionReplay/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
if args.apk_dir: apks=[str(args.apk_dir/Path(p).name) for p in apks]
(root/('run-manifest-'+'-'.join(args.modes)+'.json')).write_text(json.dumps({'args':vars(args),'apkSha256':{p:hashlib.sha256(Path(p).read_bytes()).hexdigest() for p in apks}},default=str,indent=2),encoding='utf-8')
def call(tail):
    return subprocess.run(adb+tail,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,check=True).stdout
for apk in apks:
    print(call(['install','-r',apk]).decode(),flush=True)
for scene in args.scenes:
    for repeat in range(args.repeats):
        # Rotate mode order to reduce a systematic warm-up/order bias.
        modes=args.modes
        modes=modes[repeat%len(modes):]+modes[:repeat%len(modes)]
        for mode in modes:
            name=f'{scene}-{mode}-{args.level}-{repeat}'
            print('START',name,flush=True)
            call(['shell','input','keyevent','KEYCODE_WAKEUP'])
            trace_path='/data/misc/perfetto-traces/replay-benchmark.pftrace'
            if args.perfetto:
                config=root/'trace-config.pbtxt'
                config.write_text('''buffers { size_kb: 65536 fill_policy: RING_BUFFER }
duration_ms: 90000
data_sources { config { name: "linux.ftrace" ftrace_config {
 ftrace_events: "sched/sched_switch" ftrace_events: "sched/sched_waking"
 ftrace_events: "power/cpu_frequency" ftrace_events: "power/cpu_idle"
 atrace_categories: "dalvik" atrace_categories: "view" atrace_categories: "gfx"
 atrace_apps: "fun.abbas.replay.glidetest"
} } }
data_sources { config { name: "linux.process_stats" process_stats_config { scan_all_processes_on_start: true proc_stats_poll_ms: 100 } } }
data_sources { config { name: "linux.sys_stats" sys_stats_config { meminfo_period_ms: 1000 } } }
''',encoding='utf-8')
                call(['push',str(config),'/data/misc/perfetto-configs/replay-trace.pbtxt'])
                trace_pid=call(['shell','perfetto','--background-wait','--txt','-c','/data/misc/perfetto-configs/replay-trace.pbtxt','-o',trace_path]).decode().strip().splitlines()[-1]
            output=call(['shell','am','instrument','-w','-r','-e','class','fun.abbas.replay.performance.VisualLiveInstrumentedTest','-e','scene',scene,'-e','mode',mode,'-e','level',str(args.level),'-e','run',str(repeat),'-e','seconds',str(args.seconds),package+'.test/androidx.test.runner.AndroidJUnitRunner'])
            (root/(name+'.log')).write_bytes(output)
            if args.perfetto:
                import time
                call(['shell','kill','-TERM',trace_pid]);time.sleep(2)
                (root/(name+'.pftrace')).write_bytes(call(['exec-out','cat',trace_path]))
            if b'OK (1 test)' not in output:
                raise RuntimeError(output.decode(errors='replace'))
            for extension in ['.json']+(['.replay' if mode=='paired-json' else '.replay.vsc' if mode=='visual' else '.replay.pb'] if mode!='none' else [])+(['.vsc2','.vsc2.stats.json'] if mode.startswith('paired') else ['.replay.vsc.stats.json'] if mode=='visual' else []):
                (root/(name+extension)).write_bytes(call(['exec-out','run-as',package,'cat','files/visual-live/'+name+extension]))
            print('DONE',name,flush=True)
(root/'device.json').write_text(json.dumps({'serial':args.serial,'properties':call(['shell','getprop']).decode()},indent=2),encoding='utf-8')
