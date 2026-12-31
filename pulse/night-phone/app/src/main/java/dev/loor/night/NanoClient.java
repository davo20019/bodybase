package dev.loor.night;

import com.google.mlkit.genai.prompt.*;
import com.google.mlkit.genai.prompt.java.GenerativeModelFutures;
import com.google.mlkit.genai.common.DownloadCallback;
import com.google.mlkit.genai.common.GenAiException;
import java.util.function.IntConsumer;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** One foreground operation. Android owns the model. Downloads require a separate user action. */
final class NanoClient implements ReportFinder.Model {
    private final GenerativeModelFutures client=GenerativeModelFutures.from(Generation.INSTANCE.getClient());

    private static <T> T await(Future<T> job,int seconds)throws Exception{
        try{return job.get(seconds,TimeUnit.SECONDS);}
        finally{if(!job.isDone())job.cancel(true);}
    }
    @Override public int status()throws Exception{return await(client.checkStatus(),10);}

    @Override public void download(IntConsumer percent)throws Exception{
        var callback=new DownloadCallback(){
            private volatile long total;
            private volatile boolean failed;
            private int last=-1;
            @Override public void onDownloadStarted(long size){total=size;}
            @Override public void onDownloadFailed(GenAiException error){failed=true;}
            @Override public void onDownloadProgress(long bytes){
                if(total<=0)return;
                int value=(int)Math.min(100,100.0*bytes/total);
                if(value>last){last=value;percent.accept(value);}
            }
        };
        await(client.download(callback),1800);
        if(callback.failed)throw new IllegalStateException();
    }

    @Override public String select(String prompt)throws Exception{
        var request=new GenerateContentRequest.Builder(new TextPart(prompt));
        request.setTemperature(0.0f);
        request.setMaxOutputTokens(512);
        var response=await(client.generateContent(request.build()),25);
        if(response.getCandidates().size()!=1)return "";
        var candidate=response.getCandidates().get(0);
        Integer reason=candidate.getFinishReason();
        return reason==null||reason==Candidate.FinishReason.STOP?candidate.getText():"";
    }
    @Override public void close(){client.getGenerativeModel().close();}
}
