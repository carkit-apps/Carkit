package t.tone;
import android.app.Activity; import android.media.*; import android.os.*; import android.util.Log;
public class Main extends Activity {
  static volatile boolean run;
  @Override protected void onCreate(Bundle b){ super.onCreate(b); if(run) return; run=true;
    final float vol=getIntent().getFloatExtra("vol",1f);
    new Thread(()->{ int r=48000; int m=AudioTrack.getMinBufferSize(r,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT);
      AudioTrack t=new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
       .setAudioFormat(new AudioFormat.Builder().setSampleRate(r).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()).setBufferSizeInBytes(m*2).build();
      t.setVolume(vol); t.play(); short[] s=new short[960]; long n=0;
      while(run){ for(int i=0;i<480;i++,n++){ short v=(short)(16000*Math.sin(2*Math.PI*1000*n/r)); s[2*i]=v; s[2*i+1]=v; } t.write(s,0,960);} t.release(); }).start(); }
  @Override protected void onDestroy(){ run=false; super.onDestroy(); }
}
