package com.ganguydhrubo.aira.shell;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Surface;

// Long-running service in a process with the shell identity (uid 2000): the built-in helper started through wireless debugging.
interface IAiraShell {
    int createDisplay(in Surface surface, int width, int height, int dpi) = 1;
    void releaseDisplay(int displayId) = 2;
    // 0=started 1=the user is using the app on the main screen (not started, main screen not disturbed) 2=no launchable entry 3=error
    int startApp(int displayId, String packageName) = 3;
    int topTaskId(int displayId) = 4;
    boolean moveTask(int taskId, int displayId) = 5;
    boolean injectKey(int displayId, int keyCode) = 6;
    boolean injectTap(int displayId, int x, int y) = 7;
    boolean setAudioMuted(String packageName, boolean muted) = 8;
    // Cold start: first ends the app's process and then starts it; the return value is the same as startApp; if the user is using it on the main screen it is not ended and 1 is returned;
    // if the app still has tasks outside Aira's display it is not ended, a normal start is done instead and 4 is returned
    int restartApp(int displayId, String packageName) = 9;
    // The package's current PLAY_AUDIO mode (allow/ignore/default...); returns null if it cannot be read
    String getAudioMode(String packageName) = 10;
    // Sets PLAY_AUDIO back to the given mode; used to restore from the persisted record after Aira exits abnormally
    boolean setAudioMode(String packageName, String mode) = 11;
    // The display the task is on; returns -1 if the task no longer exists
    int displayOfTask(int taskId) = 12;
    // The package that owns the topmost page of the task; returns null if the task does not exist
    String packageOfTask(int taskId) = 13;
    // Sets the clipboard to this plain text with the shell identity (without the system "Copied" popup), for pasting into editors that only accept real input.
    // The content is marked sensitive (API 33+). The original clipboard is saved before the first set; if it cannot be read it is left alone. Returns 0=set 1=original clipboard unreadable (unchanged) 2=error
    int setClipText(String text) = 14;
    // Restores the clipboard from before setClipText (cleared if it was empty); if the user already replaced it, it is left alone and counted as done; if it cannot be read right now the record is kept and false is returned to retry next time
    boolean restoreClip() = 15;
    // Opens a link or an Android settings page (when action is empty, opens uri with VIEW; packageName limits which app opens it).
    // The return value is the same as startApp, plus 5=no app can open it 6=link not allowed; if the resolved app has a task on the main screen it is not started and 1 is returned
    int startView(int displayId, String action, String uri, String packageName) = 17;
    // The Aira virtual display holding this package's task (used for parallel-task conflict checks); returns -1 if it is not on any Aira display
    int displayOfPackage(String packageName) = 18;
    // The user's clipboard text from before setClipText (empty string if it was empty or not text); returns null if there is nothing to restore. For Aira to keep an encrypted backup and restore after the process is killed
    String savedClipText() = 19;
    // If the clipboard still holds the ours that Aira put in, swaps back the user's original text (an empty string clears it); if the user already replaced it, it is left alone
    // Returns true if restored, already replaced by the user, or no longer needed; returns false if it cannot be read or written right now, and the caller keeps the encrypted backup
    boolean restoreClipText(String original, String ours) = 20;
    // The [uid, pid] of the service's process; before accepting the built-in helper's Binder, Aira uses it to confirm the helper is in the process that came to hand over
    int[] identity() = 21;
    // Undoes the changes left by this binding of Aira (restore the clipboard, unmute, release all virtual displays) without exiting the process; used when the built-in helper is unbound
    void releaseAll() = 22;
    // Connects, with the shell identity, to the debug socket of Aira's own WebView (abstract name webview_devtools_remote_<pid>, the pid must be Aira's process),
    // and hands back the connected socket; returns null if the name is invalid or the connection fails. Used when Aira's own direct connection is blocked by the system
    ParcelFileDescriptor openDevtoolsSocket(String name) = 23;
    // Runs a command with the shell identity in the context of the virtual display already built for this task; returns exitCode and output.
    Bundle runSystemCommand(int displayId, String command) = 24;
    // Full class name of the topmost Activity on the current virtual display; returns null when there is no task.
    String topActivity(int displayId) = 25;
    // Sends Ctrl+key to this display (only A select-all and V paste are allowed): 0=pressed but not delivered 1=full key delivered 2=possibly only part delivered
    int injectCtrlKey(int displayId, int keyCode) = 26;
    // Raw output of `pm list users`; null on error
    String listUsers() = 27;
    // Raw output of `pm list packages --user <userId>`; null on error
    String listPackages(int userId) = 28;
    // Whether the package is a system app (including updated system apps); returns false if not found
    boolean isSystemPackage(String packageName) = 29;
    // Shares a piece of text to the package (ACTION_SEND text/plain, EXTRA_TEXT), starting it on this display; the return value is the same as startApp, plus 5=the package has no page that accepts text shares;
    // if the package has a task on the main screen it is not started and 1 is returned
    int startShare(int displayId, String packageName, String text) = 30;
    // Watches the main screen for windowMs from now: any task that comes to the top of the main screen during this time is recorded (see mainArrivals); returns the task currently on top of the main screen, or -1 if none.
    // Called before every Agent action: when an app opens another app from the background rather than from its page on Aira's display, the system puts it on the main screen, and Aira uses this to detect it and move it back
    int watchMainScreen(int windowMs) = 31;
    // Tasks that came to the top of the main screen after sinceUptimeMs (SystemClock.uptimeMillis), in order; fields are in MainScreenWatch.toBundle. null on error
    Bundle mainArrivals(long sinceUptimeMs) = 32;
    // The user the task belongs to (clones and work profiles are other users); returns -1 if the task does not exist
    int userOfTask(int taskId) = 33;
    // One finger stroke of touch on Aira's own display: at times[i] ms (relative to press) the finger is at (xs[i], ys[i]); the first point is down and the last point is up.
    // Injected point by point on the timeline and returns only after all are injected (about 10 seconds at most); returns false if it is not an Aira display, the arguments are wrong, or the press was not injected successfully
    boolean injectStroke(int displayId, in int[] xs, in int[] ys, in long[] times) = 34;
    // System actions (set alarm, set timer, open the alarm list, open a prefilled new event; see SystemIntents; no other intent is ever started), started on this display.
    // First started with the shell identity; when the receiving page requires a permission that Aira has (such as setting alarms) and the shell does not, the asAira prepared by Aira is sent instead (started with Aira's identity,
    // the display stays this one). The return value is the same as startView: 5=no page handles it, 6=not on the allowed list; if the receiving app has a task on the main screen it is not started and 1 is returned
    int startSystemAction(int displayId, in Intent intent, in PendingIntent asAira) = 35;
    // Runs one command for settings with the shell identity (grants, accessibility list, etc.; same as running over an already paired wireless debugging), not limited to a display; returns exitCode and output.
    // When the helper was started from a computer over USB and wireless debugging was never paired, this is the only way for Aira to run such commands
    Bundle runCommand(String command) = 36;
    // Whether the helper should relaunch Aira after its process is killed (RestoreWish.flags: 1=relaunch 2=write back the accessibility service before relaunching).
    // The helper cannot read Aira's settings and keeps only the last one handed over; Aira hands one over after every handoff and whenever the wish changes
    void setRestoreWish(int flags) = 37;
    // The other users' copies that can open apps inside them (clones, work profiles and the like; rules in AppCopies): users=int[] ids, summary=one line for diagnostics
    // (ids, flags, type, profile group; not names or what is installed); null if the users cannot be read
    Bundle appCopyUsers() = 38;
    // Opens the package in the copy of another user userId, started on this display; only the copies listed in appCopyUsers are accepted, anything else returns 8. The return value is the same as startApp / restartApp.
    // Occupancy on the main screen and on Aira's other display is judged for this copy only (package name + user): when the user is using the original copy on the main screen this copy is not blocked, and vice versa.
    // With cold, only the processes in this user's copy are ended and the other copy is left alone; when userId is Aira's own user it is the same as startApp / restartApp
    int startAppInUser(int displayId, String packageName, int userId, boolean cold) = 39;
    // The Aira virtual display holding the task of this package in the copy for userId; returns -1 if it is not on any Aira display
    int displayOfPackageInUser(String packageName, int userId) = 40;

    // Main-screen device preparation, separate from the virtual display key whitelist; credentials pass only through Binder, never through the shell command line.
    boolean wakeDevice() = 41;
    boolean dismissDeviceKeyguard() = 42;
    // clear=number of existing characters to delete before typing (0 for an empty field, so that DEL on an empty field does not close the password page on some systems)
    boolean enterDeviceCredential(int kind, in byte[] credential, int clear) = 43;

    // Same as getAudioMode / setAudioMuted / setAudioMode, acting on the copy in userId (clones, work profiles);
    // when userId is Aira's own user it is the same as the originals. PLAY_AUDIO is set per package + user, and the two copies do not affect each other
    String getAudioModeInUser(String packageName, int userId) = 44;
    boolean setAudioMutedInUser(String packageName, int userId, boolean muted) = 45;
    boolean setAudioModeInUser(String packageName, int userId, String mode) = 46;
    // The package (copy in userId) has a visible task on the main screen, meaning the user is using it on the main screen; returns true when the main screen cannot be seen clearly
    boolean visibleOnMainScreen(String packageName, int userId) = 47;

    // Task end: handles the apps on this display by the rules (see AppsAfterTask), then releases the display. Those kept are moved to the main screen and placed last (not in front of the user),
    // those making sound and those in close are closed with the display. keep / close are keys marked by the model (package name, or package@user for the other copy).
    // Returns AppsAfterTask.KEY_*: kept=the keys kept, closed="key:reason" for those closed, note=a one-line reason when the move was not possible (may be empty). null if it is not an Aira display
    Bundle finishDisplay(int displayId, in String[] keep, in String[] close) = 48;
    // When the secure lock screen is still on the notification or fingerprint page, performs one targeted generic swipe up to SystemUI; carries no credentials.
    boolean revealDeviceCredential() = 49;

    // Only on Aira's virtual display, in the specified topmost task, types printable ASCII as key events; control characters are not sent
    // 0=not sent 1=all events delivered 2=delivery uncertain (maybe only a prefix was typed)
    int injectAsciiText(int displayId, int taskId, String packageName, String text) = 50;

    // Performs one targeted tap on SystemUI, for fallback buttons such as "Use password" on a biometric-first lock screen; carries no credentials.
    boolean revealDeviceCredentialTap(int x, int y) = 51;

    // Call audio is independent of call control. 0=automatic, 1=direct carrier audio, 2=Android PSTN redirection.
    Bundle probeCallAudio(int mode) = 52;
    // Only for ACTIVE carrier calls; the owner is per call and stops on death. The readable downlink and writable uplink anonymous pipes are both mono PCM16LE.
    Bundle openCallAudio(int mode, IBinder owner) = 53;
    void stopCallAudio(IBinder owner) = 54;
    boolean flushCallAudio(IBinder owner) = 55;
    Bundle callAudioStats(IBinder owner) = 56;

    // Absolute path under /sdcard or /storage/emulated/<user> of the current user, sorted by name; afterName=null the first time, limit is 1..128.
    // status=ok/not_found/denied/not_directory/invalid/io_error; on success names and types
    // (0=other or link 1=regular file 2=directory) have equal length, and a non-empty next is passed to the next page; no snapshot is guaranteed if the directory changes.
    Bundle listFiles(String path, String afterName, int limit) = 57;
    // Opens a regular file read-only; result status=ok/not_found/denied/not_file/invalid/io_error,
    // on success fd is a ParcelFileDescriptor and the caller must close it. The path is accessed with the shell's permissions.
    Bundle openFile(String path) = 58;
    // Read-only, bounded search; returns status, paths, visited, truncated and an optional reason.
    Bundle searchFiles(String path, String name, String extension, long modifiedAfter, long modifiedBefore, int maxDepth, int maxEntries, int timeoutMs) = 59;
    // Replace the device-file bridge policy. Empty roots deny all access; protocol and revision are separate.
    Bundle setDeviceFilePolicy(int protocol, String session, long revision, in String[] roots, in boolean[] recursive) = 60;

    // Shares a file in the workspace to a package: ACTION_SEND + EXTRA_STREAM, the content URI is already granted for reading; only opens the share page and does not send.
    int startShareFile(int displayId, String packageName, String uri, String mime, String text) = 61;

    // Resizes Aira's virtual display in place and replaces the Surface that receives the picture, keeping the tasks on the display.
    boolean resizeDisplay(int displayId, in Surface surface, int width, int height, int dpi) = 62;

    // Finds a task of the same app, preferring the specified display, then the main screen, then other displays. Returns [taskId, displayId], empty if no task, null if reading fails.
    @nullable int[] findTaskForPackage(String packageName, int userId, int displayId) = 63;

    // Reuses the previously fixed transaction numbers; AIDL requires either all methods to be numbered or none
    void destroy() = 16777114;
}
