package in.compactintelligence.app;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
  @Override
  public void onCreate(Bundle savedInstanceState) {
    registerPlugin(LocalModelPlugin.class);
    registerPlugin(OfflineVoicePlugin.class);
    super.onCreate(savedInstanceState);
  }
}
