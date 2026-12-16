#!/usr/bin/env python3
"""Keep src/main/resources/data/capstone_groups.json true to the Capstone project pages.

A mentor's choices are keyed by a project's permalink ("/capstone/ocsvr/"), and the group chat that belongs to the
project is the group named by the project page's front matter, capstone_project.team_group, in the Pages repository.
Spring can't read those pages, so capstone_groups.json carries the pairs (see CapstoneGroupMap.java). This script writes
that file from the pages' own source. It reads front matter, not the rendered site, so a change to the site's layout
can't break it.

Only the sources are read: _projects/systems/capstone/posts/**.md. The copies under _posts/ are generated from them.

  python3 scripts/sync_capstone_groups.py --pages ../pages            rewrite the file
  python3 scripts/sync_capstone_groups.py --pages ../pages --check    change nothing; exit 1 if the file is out of date

--pages must be an up-to-date copy of the Pages repository: a stale one lacks the newest projects, and the file would
lose them. So a rewrite that would remove more than half of the projects in the file is refused unless you pass
--allow-removals. (git fetch, then export what is needed without touching your working tree:
git -C ../pages archive upstream/main _projects/systems/capstone/posts | tar -x -C /tmp/pages_src, and use
--pages /tmp/pages_src.)

Run it when a project page is added, renamed, or given or changed its team_group, and commit the result. --check is
for a reviewer or a CI step: it names every project that has to be added, removed or changed.

A post with a capstone_project but no team_group has no chat and is left out. A post that names a team_group but can't
be listed is an error, and nothing is written: no permalink, a permalink that isn't "/capstone/<name>/" (the only
kind Spring can choose), a group that isn't a text, a group named for a class (CSA, CSP, CSH or CSSE, which the Pages
build refuses too), or one permalink on two posts.

Needs PyYAML (pip install pyyaml).
"""
import argparse
import json
import os
import re
import sys

try:
    import yaml
except ImportError:  # pragma: no cover
    sys.exit("This script reads YAML front matter and needs PyYAML: pip install pyyaml")

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
DEFAULT_OUT = os.path.join(REPO, "src", "main", "resources", "data", "capstone_groups.json")
POSTS = os.path.join("_projects", "systems", "capstone", "posts")
PROJECT = re.compile(r"/capstone/[a-z0-9-]+/")
CLASS_GROUPS = {"CSA", "CSP", "CSH", "CSSE"}


class SyncError(Exception):
    """The pages can't be turned into the file; the message names the post."""


def front_matter(text):
    """The YAML between the first two '---' lines of a post, as a dict, or {} when there is none."""
    lines = text.split("\n")
    if not lines or lines[0].strip() != "---":
        return {}
    for end in range(1, len(lines)):
        if lines[end].strip() == "---":
            loaded = yaml.safe_load("\n".join(lines[1:end]))
            return loaded if isinstance(loaded, dict) else {}
    return {}


def read_pairs(pages):
    """{permalink: group name} from the project posts under a checkout of the Pages repository."""
    posts = os.path.join(pages, POSTS)
    if not os.path.isdir(posts):
        raise SyncError(f"{posts} is not a folder: --pages should be a checkout of the Pages repository")
    pairs, seen = {}, {}
    for folder, _dirs, files in sorted(os.walk(posts)):
        for name in sorted(files):
            if not name.endswith(".md"):
                continue
            path = os.path.join(folder, name)
            shown = os.path.relpath(path, pages)
            with open(path, encoding="utf-8") as fh:
                try:
                    data = front_matter(fh.read())
                except yaml.YAMLError as error:
                    raise SyncError(f"{shown}: the front matter is not valid YAML: {error}") from error
            project = data.get("capstone_project")
            if not isinstance(project, dict) or "team_group" not in project:
                continue
            group, permalink = project["team_group"], data.get("permalink")
            if not isinstance(group, str) or not group.strip():
                raise SyncError(f"{shown}: capstone_project.team_group must be the name of the team's group, as a text")
            if group.strip().upper() in CLASS_GROUPS:
                raise SyncError(f"{shown}: team_group is the class group {group}, not the team's own group")
            if not isinstance(permalink, str) or not PROJECT.fullmatch(permalink.strip()):
                raise SyncError(f"{shown}: the permalink {permalink!r} is not like /capstone/example/, the only kind of project Spring can choose")
            permalink = permalink.strip()
            if permalink in seen:
                raise SyncError(f"{shown}: the permalink {permalink} is also used by {seen[permalink]}")
            seen[permalink] = shown
            pairs[permalink] = group.strip()
    return pairs


def render(pairs):
    """The file's text: one project a line, in permalink order, as it is committed."""
    return "{\n" + ",\n".join(f"  {json.dumps(key)}: {json.dumps(pairs[key])}" for key in sorted(pairs)) + "\n}\n"


def parse_current(text):
    """(the projects in the file's text, a note or None). A file that isn't valid JSON is out of date, and is read past a trailing comma when it can be."""
    if not text.strip():
        return {}, None
    try:
        loaded = json.loads(text)
    except json.JSONDecodeError as error:
        # a trailing comma is the usual hand-edit mistake: read past it, so only the real differences are listed
        try:
            loaded = json.loads(re.sub(r",(\s*})", r"\1", text))
        except json.JSONDecodeError:
            return {}, f"the file is not valid JSON ({error}); the script writes it afresh"
        if isinstance(loaded, dict):
            return loaded, f"the file is not valid JSON ({error}), so Spring would not start with it"
    if not isinstance(loaded, dict):
        return {}, "the file is not one object of permalinks and group names; the script writes it afresh"
    return loaded, None


def differences(current, wanted):
    """What has to change in the file, one line each."""
    old, note = parse_current(current)
    if note and not old:
        return [note] + [f"add     {key} -> {wanted[key]}" for key in sorted(wanted)]
    out = [note] if note else []
    out += [f"add     {key} -> {wanted[key]}" for key in sorted(set(wanted) - set(old))]
    out += [f"remove  {key} (was {old[key]})" for key in sorted(set(old) - set(wanted))]
    out += [f"change  {key}: {old[key]} -> {wanted[key]}" for key in sorted(set(old) & set(wanted)) if old[key] != wanted[key]]
    if not out and current != render(wanted):
        out.append("the same projects, written differently: run the script to tidy the file")
    return out


def main(argv=None):
    parser = argparse.ArgumentParser(description="Write capstone_groups.json from the Capstone project pages.")
    parser.add_argument("--pages", required=True, help="a checkout of the Pages repository")
    parser.add_argument("--out", default=DEFAULT_OUT, help="the file to write (default: the one Spring reads)")
    parser.add_argument("--check", action="store_true", help="change nothing; exit 1 if the file is out of date")
    parser.add_argument("--allow-removals", action="store_true", help="write even when more than half of the projects in the file would go")
    args = parser.parse_args(argv)
    try:
        pairs = read_pairs(args.pages)
    except SyncError as error:
        print(f"capstone_groups.json not written: {error}", file=sys.stderr)
        return 2
    wanted = render(pairs)
    current = ""
    if os.path.exists(args.out):
        with open(args.out, encoding="utf-8") as fh:
            current = fh.read()
    if current == wanted:
        print(f"{os.path.relpath(args.out, REPO)} is up to date: {len(pairs)} projects")
        return 0
    if args.check:
        print(f"{os.path.relpath(args.out, REPO)} is out of date:")
        for line in differences(current, pairs):
            print("  " + line)
        return 1
    old, _unreadable = parse_current(current)
    gone = sorted(set(old) - set(pairs))
    if len(gone) * 2 > len(old) and not args.allow_removals:
        print(f"capstone_groups.json not written: it would remove {len(gone)} of the {len(old)} projects in the file. "
              "Is --pages an up-to-date copy of the Pages repository? Pass --allow-removals if that is really what you want.", file=sys.stderr)
        return 2
    with open(args.out, "w", encoding="utf-8") as fh:
        fh.write(wanted)
    print(f"wrote {os.path.relpath(args.out, REPO)}: {len(pairs)} projects")
    for line in differences(current, pairs):
        print("  " + line)
    return 0


if __name__ == "__main__":
    sys.exit(main())
