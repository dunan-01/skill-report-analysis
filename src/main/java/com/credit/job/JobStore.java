package com.credit.job;
import com.credit.job.Job;
import com.credit.support.Support;
import static com.credit.support.Support.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.*;

/** Atomic HTTP job metadata only; investigation reports and business execution stay unchanged. */
public final class JobStore {
    public final Path root;
    public JobStore(Path root) { this.root=root.toAbsolutePath().normalize(); }
    public synchronized void save(Job job) {
        Path dir=job.trail.root.toAbsolutePath().normalize();
        Path temp=null;
        try {
            Files.createDirectories(dir);
            var request=new LinkedHashMap<>(job.r.context());
            request.put("user_materials",str(job.r.materials().get("text")));
            if (!job.r.interfaceParams().isEmpty()) request.put("interface_params",job.r.interfaceParams());
            var artifacts=new LinkedHashMap<String,Object>();
            if(job.artifacts!=null)for(var entry:job.artifacts.entrySet()) {
                Path path=entry.getValue().toAbsolutePath().normalize();
                if(!path.startsWith(dir))throw new IOException("产物路径超出调查目录");
                artifacts.put(entry.getKey(),dir.relativize(path).toString().replace('\\','/'));
            }
            var value=map("version",1,"id",job.id,"request_id",job.requestId,"request",request,
                    "started_at",job.started,"status",job.status,"finished_at",job.finished,
                    "error",job.error,"artifacts",artifacts,"parent_id",job.parentId,"single_agent",job.singleAgent,"provider_mode",job.providerMode);
            temp=Files.createTempFile(dir,".job-",".tmp");
            Files.writeString(temp,json(value));
            try { Files.move(temp,dir.resolve("job.json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch(AtomicMoveNotSupportedException ignored){Files.move(temp,dir.resolve("job.json"),StandardCopyOption.REPLACE_EXISTING);}
        }catch(IOException error){throw new UncheckedIOException(error);}
        finally{if(temp!=null)try{Files.deleteIfExists(temp);}catch(IOException ignored){}}
    }
    public List<Job> load() {
        var restored=new ArrayList<Job>();
        if(!Files.isDirectory(root))return restored;
        try(var dirs=Files.newDirectoryStream(root)) {
            for(Path dir:dirs) {
                String id=dir.getFileName().toString();
                if(!id.matches("[0-9a-f]{32}")||!Files.isDirectory(dir)||Files.isSymbolicLink(dir))continue;
                Path file=dir.resolve("job.json");if(!Files.isRegularFile(file)||Files.isSymbolicLink(file))continue;
                try {
                    if(Files.size(file)>100_000)throw new IOException("任务记录过大");
                    var value=obj(parse(Files.readString(file)));
                    if(!id.equals(value.get("id"))||!Integer.valueOf(1).equals(value.get("version")))throw new IOException("任务记录格式不匹配");
                    var request=Request.fromStored(value.get("request"));
                    var job=new Job(id,request,root,str(value.get("started_at")),str(value.get("request_id")));
                    job.singleAgent=str(value.get("single_agent"));
                    job.parentId=str(value.get("parent_id"));
                    job.providerMode=str(value.get("provider_mode"));
                    job.status=str(value.get("status"));job.finished=(String)value.get("finished_at");job.error=(String)value.get("error");
                    var artifacts=new LinkedHashMap<String,Path>();
                    var allowed=new HashSet<>(Set.of("html","summary","audit","redline_review"));NODES.forEach(n->allowed.add(n.key()));
                    boolean missing=false;
                    for(var entry:obj(value.get("artifacts")).entrySet()) {
                        if(!allowed.contains(entry.getKey()))continue;
                        Path relative=Path.of(str(entry.getValue())),path=dir.resolve(relative).normalize();
                        if(relative.isAbsolute()||!path.startsWith(dir))throw new IOException("产物路径无效");
                        if(!Files.isRegularFile(path)||!path.toRealPath().startsWith(dir.toRealPath())){missing=true;continue;}
                        artifacts.put(entry.getKey(),path);
                    }
                    job.artifacts=Map.copyOf(artifacts);
                    if(Set.of("queued","running").contains(job.status)) {
                        job.status="failed";job.finished=now();job.error="服务重启前调查尚未完成，任务已中断，未自动重跑。可在工作台选择断点续跑。";
                        job.trail.emit("system","job","failed",job.error);save(job);
                    }else if(!JobService.TERMINAL.contains(job.status))throw new IOException("任务状态无效");
                    else if(job.status.equals("succeeded")&&(missing||!artifacts.containsKey("html")||NODES.stream().noneMatch(n->artifacts.containsKey(n.key())))) {
                        job.status="failed";job.error="历史调查的部分产物缺失，无法完整展示报告，请检查调查输出目录。";save(job);
                    }
                    restored.add(job);
                }catch(Exception invalid){System.err.println("["+id+"] 无法恢复任务元数据，请检查 job.json 和调查目录。");}
            }
        }catch(IOException error){throw new UncheckedIOException(error);}
        return restored;
    }
}
