"""Run on JDK 17 with Maven. Use --check to run the offline regression suite."""
from pathlib import Path
import os
import shutil
import subprocess
import sys

root = Path(__file__).resolve().parent
os.chdir(root)
mvn = shutil.which("mvn")
java = shutil.which("java")
if not mvn or not java:
    sys.exit("JDK 17 and Maven 3.8+ must be on PATH")
args = sys.argv[1:]
check = "--check" in args
entry = "com.libreserve.app." + ("Checks" if check else "Main")
subprocess.run([mvn, "-q", "test-compile", "dependency:build-classpath",
                "-Dmdep.outputFile=target/cp.txt"], check=True)
jars = Path("target/cp.txt").read_text(encoding="utf-8").strip()
classpath = os.pathsep.join(["target/classes", "target/test-classes", jars])
cmd = [java, "-Dfile.encoding=UTF-8", "-cp", classpath, entry]
if not check:
    cmd += args
sys.exit(subprocess.call(cmd))
