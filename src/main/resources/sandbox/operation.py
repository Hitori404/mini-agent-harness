import base64, datetime, os, pathlib, socket, tempfile
from zoneinfo import ZoneInfo

# 固定程序每次在无特权的新进程中运行，不解释用户路径或命令。

status = dict(line.split(':', 1) for line in open('/proc/self/status') if ':' in line)
if (os.environ.get('OPENSANDBOX_ID') != os.environ['EXPECTED_INSTANCE']
        or os.geteuid() != 65534 or os.getegid() != 65534
        or int(status['CapEff'], 16) != 0 or int(status['NoNewPrivs']) != 1
        or any(key.startswith(('AGENT_', 'DOCKER_', 'MYSQL_')) for key in os.environ)
        or os.path.exists('/var/run/docker.sock')):
    raise RuntimeError('isolation')
op = os.environ['OP']
if op == 'check':
    with socket.socket() as probe:
        probe.settimeout(0.4)
        try:
            probe.connect((os.environ['ADDRESS'], int(os.environ['PORT'])))
        except (TimeoutError, PermissionError):
            pass
        else:
            raise RuntimeError('egress')
    result = socket.gethostname()
elif op == 'clean':
    # 每个请求独占进程。若还有旧的同用户工具进程或临时目录，实例必须停用。
    for proc in pathlib.Path('/proc').glob('[0-9]*'):
        try:
            if int(proc.name) != os.getpid() and proc.stat().st_uid == 65534:
                raise RuntimeError('process')
        except FileNotFoundError:
            pass
    if list(pathlib.Path('/tmp').glob('agent-*')):
        raise RuntimeError('residue')
    result = socket.gethostname()
elif op == 'clock':
    zone = os.environ['ZONE']
    tz = datetime.timezone(datetime.timedelta(seconds=int(zone))) if zone.lstrip('-').isdigit() else ZoneInfo(zone)
    result = datetime.datetime.now(tz).isoformat()
elif op in ('read', 'write'):
    data = base64.b64decode(os.environ.pop('DATA'), validate=True)
    if len(data) > 65536:
        raise ValueError('size')
    with tempfile.TemporaryDirectory(prefix='agent-', dir='/tmp') as root:
        path = pathlib.Path(root) / 'text'
        path.write_bytes(data)
        result = path.read_bytes().decode('utf-8')
else:
    raise ValueError('operation')
print(os.environ['NONCE'] + ':' + base64.b64encode(result.encode('utf-8')).decode('ascii'))
