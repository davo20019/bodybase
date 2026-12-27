from pathlib import Path
import os,sys,tomllib,json,tempfile
d=Path.cwd()
if len(sys.argv)!=2:sys.exit('Provide the directory containing AIDaemon config.toml')
a=Path(sys.argv[1]).resolve()
cfg=a/'config.toml'
prev=cfg.read_text()
orig=tomllib.loads(prev)
part=orig['mcp']['bodybase']
assert part['args']==['mcp'] and part['command'].endswith('/.venv/bin/workout-tracker')
start=prev.index('[mcp.bodybase]')
end=prev.index('\n[',start)
section=prev[start:end]
binary=str(d/'aidaemon-bodybase-meals')
mcp=part['command']
args=[str(a),mcp]
section=section.replace('args = ["mcp"]','args = '+json.dumps(args)).replace(json.dumps(part['command']),json.dumps(binary))
after=prev[:start]+section+prev[end:]
part.update(command=binary,args=args)
assert tomllib.loads(after)==orig
backup=d/'bodybase-entry.before'
backup.write_text(prev[start:end])
backup.chmod(0o600)
with tempfile.NamedTemporaryFile('w',dir=a,delete=False) as f:
 f.write(after)
 f.flush()
 os.fsync(f.fileno())
assert cfg.read_text()==prev
os.replace(f.name,cfg)
print('Updated just the command and arguments for mcp.bodybase')
