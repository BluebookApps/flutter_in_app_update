import 'package:flutter_test/flutter_test.dart';
import 'package:in_app_update/in_app_update.dart';

void main() {
  test('reads the status and the download progress', () {
    final state = InAppUpdate.installStateFromEvent({
      'installStatus': 2,
      'bytesDownloaded': 450,
      'totalBytesToDownload': 1000,
      'installErrorCode': 0,
      'packageName': 'com.example',
    });
    expect(state.installStatus, InstallStatus.downloading);
    expect(state.bytesDownloaded, 450);
    expect(state.totalBytesToDownload, 1000);
    expect(state.progress, closeTo(0.45, 1e-9));
    expect(state.packageName, 'com.example');
  });

  test('progress is null while the size is unknown', () {
    final state = InAppUpdate.installStateFromEvent(
        {'installStatus': 1, 'bytesDownloaded': 0, 'totalBytesToDownload': 0});
    expect(state.installStatus, InstallStatus.pending);
    expect(state.progress, isNull);
  });

  test('an old event (just the status) still works', () {
    expect(InAppUpdate.installStateFromEvent(11).installStatus,
        InstallStatus.downloaded);
    expect(InAppUpdate.installStateFromEvent(99).installStatus,
        InstallStatus.unknown);
  });

  test('progress never goes past 1', () {
    final state = InAppUpdate.installStateFromEvent(
        {'installStatus': 2, 'bytesDownloaded': 12, 'totalBytesToDownload': 10});
    expect(state.progress, 1.0);
  });
}
