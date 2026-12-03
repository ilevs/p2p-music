package io.github.ilevs.peerlude.voicestub;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import java.util.ArrayList;

/** Answers a voice search with what install-check.sh expects to be heard. */
public class VoiceStub extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ArrayList<String> heard = new ArrayList<>();
        heard.add("Radiohead OK Computer");
        setResult(RESULT_OK, new Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, heard));
        finish();
    }
}
