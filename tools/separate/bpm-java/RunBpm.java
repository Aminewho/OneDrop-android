/** Runs the desktop's own BpmDetector (compiled from its source, unchanged) on each WAV given. */
public class RunBpm {
    public static void main(String[] args) {
        com.music.OneDrop.Service.BpmDetector detector = new com.music.OneDrop.Service.BpmDetector();
        for (String path : args) {
            System.out.println("JAVA BPM " + detector.detect(path) + "  " + path);
        }
    }
}
