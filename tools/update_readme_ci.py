"""Update the Latest CI builds table in README.md after a CI workflow run."""
import argparse
import json
import os
from datetime import datetime, timezone, timedelta
from pathlib import Path
import re
import subprocess
import sys
import urllib.error
import urllib.request

HEADING = '## Latest CI builds'
HEADER = '| Branch | Commit | Last feature | Result | Run time | Download |'
SEPARATOR = '| --- | --- | --- | --- | --- | --- |'
ANDROID_ARTIFACT_NAME = 'PGRazor-android'
DEFAULT_LIMIT = 8

RESULTS = {
    'success': '✅ Success',
    'failure': '❌ Failure',
    'timed_out': '❌ Failure',
    'startup_failure': '❌ Failure',
    'action_required': '❌ Failure',
    'cancelled': '⚪ Cancelled',
}
SKIPPED_CONCLUSIONS = {'skipped', 'neutral'}
RUN_URL_IN_ROW = re.compile(r'\]\((https://[^)\s]+)\)')
HTTPS_URL = re.compile(r'https://[^\s|()\[\]]+')
ARTIFACT_URL = re.compile(r'https://[^\s|()\[\]]+/actions/runs/[0-9]+/artifacts/[0-9]+')
RUN_ID_URL = re.compile(r'^(https://[^/]+)/([^/]+/[^/]+)/actions/runs/([0-9]+)(?:/.*)?$')


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def _clean_cell(text):
    cleaned = re.sub(r'[\r\n\t]+', ' ', text)
    cleaned = re.sub(r' {2,}', ' ', cleaned).strip()
    return re.sub(r'(?<!\\)\|', r'\\|', cleaned)


def format_branch(branch):
    cleaned = _clean_cell(branch.replace('`', '').replace('|', '/')).strip()
    if not cleaned:
        raise ValueError('Branch name must not be empty')
    return cleaned


def format_sha(sha):
    cleaned = sha.strip().lower()
    if not re.fullmatch(r'[0-9a-f]{7,40}', cleaned):
        raise ValueError(f'Invalid commit SHA: {sha!r}')
    return cleaned[:8]


def _validate_url(url, pattern, label):
    cleaned = (url or '').strip()
    if not pattern.fullmatch(cleaned):
        raise ValueError(f'Invalid {label}: {url!r}')
    return cleaned


def validate_run_url(run_url):
    return _validate_url(run_url, HTTPS_URL, 'workflow run URL')


def validate_download_url(download_url):
    return _validate_url(download_url, ARTIFACT_URL, 'artifact download URL')


def _clean_artifact_label(name):
    if not isinstance(name, str):
        raise ValueError('Artifact name must be a string')
    cleaned = _clean_cell(name.replace('[', '(').replace(']', ')')).strip()
    if not cleaned:
        raise ValueError('Artifact name must not be empty')
    return cleaned


def _artifact_priority(name):
    lowered = name.lower()
    if name == ANDROID_ARTIFACT_NAME:
        return (0, lowered)
    if 'root' in lowered or lowered.endswith(('.apk', '.zip')):
        return (1, lowered)
    return (2, lowered)


def format_download(download_url=None):
    if not download_url:
        return '—'
    if isinstance(download_url, str):
        cleaned = download_url.strip()
        if not cleaned:
            return '—'
        return f'[{ANDROID_ARTIFACT_NAME}]({validate_download_url(cleaned)})'
    links = []
    seen_urls = set()
    for label, url in download_url:
        validated = validate_download_url(url)
        if validated in seen_urls:
            continue
        seen_urls.add(validated)
        links.append(f'[{_clean_artifact_label(label)}]({validated})')
    return ', '.join(links) if links else '—'


def format_feature(message):
    for raw_line in (message or '').splitlines():
        line = _clean_cell(raw_line)
        if line:
            return line
    raise ValueError('Commit message must not be empty')


def format_result(conclusion):
    key = (conclusion or '').strip().lower()
    if key in SKIPPED_CONCLUSIONS:
        return None
    if key not in RESULTS:
        raise ValueError(f'Unsupported workflow conclusion: {conclusion!r}')
    return RESULTS[key]


IST = timezone(timedelta(hours=5, minutes=30))


def format_run_time(value):
    if value is None:
        return ''
    text = str(value).strip()
    if not text:
        return ''
    normalized = text.replace('Z', '+00:00')
    try:
        parsed = datetime.fromisoformat(normalized)
    except ValueError as exc:
        raise ValueError(f'Invalid run time: {value!r}') from exc
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    utc = parsed.astimezone(timezone.utc)
    ist = parsed.astimezone(IST)
    return f'{utc:%Y-%m-%d %H:%M} UTC ({ist:%H:%M} IST)'


def _github_get_json(url, token):
    headers = {
        'User-Agent': 'PGRazor-readme-ci-updater',
        'Accept': 'application/vnd.github+json',
        'Authorization': 'Bearer ' + token,
    }
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.build_opener(NoRedirect()).open(req, timeout=30) as response:
        return json.load(response)


def fetch_commit_message(repo, sha, token=None, root=None):
    if repo and token:
        url = f'https://api.github.com/repos/{repo}/commits/{sha}'
        data = _github_get_json(url, token)
        message = (data.get('commit') or {}).get('message', '')
        if message.strip():
            return message
    result = subprocess.run(
        ['git', 'log', '-1', '--format=%s', sha],
        cwd=root,
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode == 0 and result.stdout.strip():
        return result.stdout.strip()
    raise ValueError(f'Could not resolve commit message for {sha}')


def fetch_run_artifacts(repo, run_url, token=None):
    match = RUN_ID_URL.fullmatch((run_url or '').strip())
    target_repo = (repo or (match.group(2) if match else '')).strip()
    if not (match and target_repo and token):
        return []
    origin, _, run_id = match.groups()
    url = f'https://api.github.com/repos/{target_repo}/actions/runs/{run_id}/artifacts?per_page=100'
    data = _github_get_json(url, token)
    artifacts = []
    for artifact in data.get('artifacts') or ():
        if artifact.get('expired'):
            continue
        artifact_id = artifact.get('id')
        raw_name = artifact.get('name')
        if not (isinstance(artifact_id, int) and not isinstance(artifact_id, bool) and artifact_id > 0):
            continue
        if not isinstance(raw_name, str) or not raw_name.strip():
            continue
        artifacts.append((_clean_artifact_label(raw_name), f'{origin}/{target_repo}/actions/runs/{run_id}/artifacts/{artifact_id}'))
    artifacts.sort(key=lambda item: _artifact_priority(item[0]))
    return artifacts


def fetch_android_artifact_url(repo, run_url, token=None):
    artifacts = fetch_run_artifacts(repo, run_url, token=token)
    return artifacts[0][1] if artifacts else ''


def build_row(*, branch, sha, run_url, feature, conclusion, run_time=None, download_url=None, **aliases):
    result = format_result(conclusion)
    if result is None:
        return None
    if run_time is None:
        for key in ('run_created_at', 'created_at', 'run_started_at', 'started_at', 'run_time_utc'):
            if aliases.get(key) is not None:
                run_time = aliases[key]
                break
    time_cell = format_run_time(run_time)
    return (
        f'| `{format_branch(branch)}` '
        f'| [`{format_sha(sha)}`]({validate_run_url(run_url)}) '
        f'| {format_feature(feature)} '
        f'| {result} '
        f'| {time_cell} '
        f'| {format_download(download_url)} |'
    )


def update_readme_text(text, *, branch, sha, run_url, feature, conclusion, limit=DEFAULT_LIMIT, run_time=None, download_url=None, **aliases):
    if limit <= 0:
        raise ValueError('Row limit must be positive')
    new_row = build_row(
        branch=branch,
        sha=sha,
        run_url=run_url,
        feature=feature,
        conclusion=conclusion,
        run_time=run_time,
        download_url=download_url,
        **aliases,
    )
    if new_row is None:
        return text

    newline = '\r\n' if '\r\n' in text else '\n'
    lines = text.splitlines()
    try:
        heading_idx = next(i for i, line in enumerate(lines) if line.strip() == HEADING)
    except StopIteration as exc:
        raise ValueError(f'Missing heading {HEADING!r} in README') from exc

    idx = heading_idx + 1
    while idx < len(lines) and not lines[idx].strip():
        idx += 1

    if idx + 1 >= len(lines) or lines[idx].strip() != HEADER or lines[idx + 1].strip() != SEPARATOR:
        raise ValueError('Missing or malformed Latest CI builds markdown table')

    rows_start = idx + 2
    rows_end = rows_start
    while rows_end < len(lines) and lines[rows_end].lstrip().startswith('|'):
        rows_end += 1

    target_url = validate_run_url(run_url)
    existing = []
    for row in lines[rows_start:rows_end]:
        match = RUN_URL_IN_ROW.search(row)
        if match and match.group(1) == target_url:
            continue
        existing.append(row)

    updated_rows = [new_row, *existing][:limit]
    updated_lines = [*lines[:rows_start], *updated_rows, *lines[rows_end:]]
    trailing = newline if text.endswith(('\n', '\r\n')) else ''
    return newline.join(updated_lines) + trailing


def update_readme_file(readme_path, *, branch, sha, run_url, feature, conclusion, limit=DEFAULT_LIMIT, run_time=None, download_url=None, **aliases):
    path = Path(readme_path)
    original = path.read_text(encoding='utf-8')
    updated = update_readme_text(
        original,
        branch=branch,
        sha=sha,
        run_url=run_url,
        feature=feature,
        conclusion=conclusion,
        limit=limit,
        run_time=run_time,
        download_url=download_url,
        **aliases,
    )
    if updated != original:
        path.write_text(updated, encoding='utf-8', newline='')
        return True
    return False


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--readme', default=Path(__file__).resolve().parents[1] / 'README.md')
    parser.add_argument('--branch', default=os.environ.get('CI_BRANCH', ''))
    parser.add_argument('--sha', default=os.environ.get('CI_SHA', ''))
    parser.add_argument('--run-url', default=os.environ.get('CI_RUN_URL', ''))
    parser.add_argument('--feature', default=os.environ.get('CI_COMMIT_MESSAGE', ''))
    parser.add_argument('--conclusion', default=os.environ.get('CI_CONCLUSION', ''))
    parser.add_argument('--run-time', '--run-created-at', '--created-at', dest='run_time', default=os.environ.get('CI_RUN_TIME') or os.environ.get('CI_CREATED_AT') or os.environ.get('CI_RUN_CREATED_AT', ''))
    parser.add_argument('--download-url', default=os.environ.get('CI_DOWNLOAD_URL', ''))
    parser.add_argument('--limit', type=int, default=DEFAULT_LIMIT)
    args = parser.parse_args(argv)

    if format_result(args.conclusion) is None:
        print(f'Skipping README CI table update for conclusion {args.conclusion!r}.')
        return 0

    token = os.environ.get('GITHUB_TOKEN')
    repo = os.environ.get('GITHUB_REPOSITORY', '')
    feature = args.feature
    if not feature.strip():
        format_sha(args.sha)
        feature = fetch_commit_message(
            repo,
            args.sha.strip(),
            token=token,
            root=Path(args.readme).resolve().parent,
        )

    download_url = args.download_url
    if not download_url.strip() and args.conclusion.strip().lower() == 'success':
        download_url = fetch_run_artifacts(repo, args.run_url, token=token)

    changed = update_readme_file(
        args.readme,
        branch=args.branch,
        sha=args.sha,
        run_url=args.run_url,
        feature=feature,
        conclusion=args.conclusion,
        limit=args.limit,
        run_time=args.run_time,
        download_url=download_url,
    )
    print('Updated README CI table.' if changed else 'README CI table already up to date.')
    return 0


if __name__ == '__main__':
    try:
        sys.exit(main())
    except urllib.error.HTTPError as error:
        print(f'::error::README CI update failed with HTTP {error.code}')
        sys.exit(1)
    except Exception as error:
        print(f'::error::README CI update failed: {error}')
        sys.exit(1)
