#!/usr/bin/env python3
"""Offline checks for safe signed release version allocation and workflow gates."""
from pathlib import Path
from release_version import release_code

assert release_code('399', '1', 82) == 1399
assert release_code('400', '1', 82) > release_code('399', '1', 82)
for args in [('', '1', 82), ('0', '1', 82), ('20', '2', 82),
             ('20', '1', 1020), ('2100000000', '1', 82), ('bad', '1', 82)]:
    try:
        release_code(*args)
        raise AssertionError(f'Unsafe release number accepted: {args}')
    except ValueError:
        pass
root = Path(__file__).resolve().parents[1]
workflow = (root / '.github/workflows/android.yml').read_text()
gradle = (root / 'app/build.gradle').read_text()
for token in ('Assign automatic release version', 'tools/release_version.py',
              "github.event_name == 'push' && github.ref == 'refs/heads/main'",
              "github.event_name == 'workflow_dispatch' && inputs.signed_release != 'false'",
              "github.event_name == 'pull_request'", 'Verify the release certificate',
              'Verify release package and version', 'app-test-only-v', 'app-release-v'):
    assert token in workflow, token
assert "System.getenv('ASGHAR_VERSION_CODE')" in gradle
assert 'signingConfig signingConfigs.stableRelease' in gradle
assert "System.getenv('ASGHAR_TEST_SIGNING') == 'true'" in gradle
print('Automatic release version, trusted-event signing and test/release gates checked.')
