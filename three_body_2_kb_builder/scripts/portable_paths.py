"""Keep local checkout and home directories out of exported knowledge data."""
from pathlib import Path


REPOSITORY_ROOT = Path(__file__).resolve().parents[2]


def portable_path(path: Path) -> str:
    """Use repository-relative provenance, or just the external input's name."""
    try:
        return path.resolve().relative_to(REPOSITORY_ROOT).as_posix()
    except ValueError:
        return path.name
