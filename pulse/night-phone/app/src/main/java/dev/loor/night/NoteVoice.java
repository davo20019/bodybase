package dev.loor.night;

import android.content.*;
import android.os.*;
import android.speech.*;
import java.util.ArrayList;

/** Speech to text on this phone only. No audio is saved or sent, and there is no cloud fallback. */
final class NoteVoice implements RecognitionListener {
    interface Out {
        void words(String text);
        void ended(String problem);
    }
    static boolean available(Context c){return SpeechRecognizer.isOnDeviceRecognitionAvailable(c);}

    private final SpeechRecognizer engine;
    private final Intent request=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,4000L)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,4000L);
    private final Out out;
    private boolean closed;

    NoteVoice(Context c,Out out){
        this.out=out;
        engine=SpeechRecognizer.createOnDeviceSpeechRecognizer(c);
        engine.setRecognitionListener(this);
        engine.startListening(request);
    }
    /** Finish with what has been said so far. */
    void stop(){if(!closed)engine.stopListening();}
    void close(){if(!closed){closed=true;engine.destroy();}}

    private void end(String problem){if(closed)return;close();out.ended(problem);}
    private void words(Bundle b){
        ArrayList<String> found=b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if(!closed&&found!=null&&!found.isEmpty()&&!found.get(0).isBlank())out.words(found.get(0).trim());
    }
    @Override public void onPartialResults(Bundle b){words(b);}
    @Override public void onResults(Bundle b){words(b);end(null);}
    @Override public void onError(int code){
        if(closed)return;
        String problem=switch(code){
            case SpeechRecognizer.ERROR_NO_MATCH,SpeechRecognizer.ERROR_SPEECH_TIMEOUT->"Didn’t catch that. Tap Speak to try again, or type.";
            case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE->{
                if(Build.VERSION.SDK_INT>=33)engine.triggerModelDownload(request);
                yield "This phone is missing offline speech for your language. Accept the download if asked, then try again, or type.";
            }
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY->"The microphone is busy. Try again in a moment, or type.";
            default->"Voice notes stopped. Tap Speak to try again, or type.";
        };
        end(problem);
    }
    @Override public void onReadyForSpeech(Bundle b){}
    @Override public void onBeginningOfSpeech(){}
    @Override public void onRmsChanged(float db){}
    @Override public void onBufferReceived(byte[] data){}
    @Override public void onEndOfSpeech(){}
    @Override public void onEvent(int type,Bundle b){}
}
