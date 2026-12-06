import java.io.PrintWriter;
import java.nio.file.*;
import org.junit.platform.launcher.core.*;
import org.junit.platform.launcher.listeners.*;
import org.junit.platform.engine.discovery.DiscoverySelectors;
public class AuditJUnitRunner {
 public static void main(String[] args) throws Exception {
  var request = LauncherDiscoveryRequestBuilder.request();
  for (String name:args) request.selectors(DiscoverySelectors.selectClass("com.mango.backend.app."+name));
  var listener = new SummaryGeneratingListener();
  var launcher = LauncherFactory.create();
  launcher.registerTestExecutionListeners(listener);
  launcher.execute(request.build());
  var summary=listener.getSummary();
  summary.printTo(new PrintWriter(System.out));
  summary.printFailuresTo(new PrintWriter(System.out));
  System.exit(summary.getTotalFailureCount()==0 ? 0:1);
 }
}
