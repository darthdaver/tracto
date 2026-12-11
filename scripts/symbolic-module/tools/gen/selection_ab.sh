#!/bin/zsh
# Runs the module on a fresh copy of a kept clone of the first pass, with a configuration (with or without the
# selection): selection_ab.sh <id> <jar> <label> <config> [<new-tests file>]
# The copy (cleaned of the generated files) goes to tmp/gen/ab/<label>/<id>; an existing folder is never reused or
# erased (the module writes into the repository it analyses): use another label. Then the oracles stage (with
# --new-tests=<file> when given) and the tokens stage, with -Xmx12g ${JVM_OPTS}; prints one line with the exit
# status and the seconds of each, and exits 1 when a stage fails. The checks against the first pass:
# tools/gen/selection_check.py <id> <label>.
if [ $# -lt 4 ] || [ $# -gt 5 ]; then
    echo "usage: selection_ab.sh <id> <jar> <label> <config> [<new-tests file>]" >&2
    exit 2
fi
id=$1; jar=$2; label=$3; config=$4; newtests=$5
M=/Users/usi/repositories/tracto/scripts/symbolic-module
RUN=$M/tmp/gen/issta2027/run
D=$M/tmp/gen/ab/$label/$id
export JAVA_HOME=/Users/usi/repositories/tracto/scripts/utils/resources/sdkman/candidates/java/21.0.6-amzn
# the caller may give paths relative to its folder: make them absolute before moving
jar=${jar:A}; config=${config:A}; [ -n "$newtests" ] && newtests=${newtests:A}
cd $M || exit 1
if [ -e $D ]; then echo "$D exists: use another label" >&2; exit 2; fi
mkdir -p $D
cp -c -R $RUN/work/$id $D/repo && git -C $D/repo clean -fdq -e processed_libs || { echo "$id $label: copy failed" >&2; exit 1; }
extra=()
[ -n "$newtests" ] && extra=(--new-tests=$newtests)
s=$(date +%s)
caffeinate -is $JAVA_HOME/bin/java -Xmx12g ${=JVM_OPTS} -jar $jar oracles $id $D/repo $D/output $M auto $config $extra > $D/oracles.log 2>&1
o=$?; os=$(($(date +%s) - s)); s=$(date +%s)
caffeinate -is $JAVA_HOME/bin/java -Xmx12g ${=JVM_OPTS} -jar $jar tokens $id $D/repo $D/output $M auto > $D/tokens.log 2>&1
t=$?; ts=$(($(date +%s) - s))
echo "$id $label: oracles exit $o ${os} s, tokens exit $t ${ts} s"
[ $o -eq 0 ] && [ $t -eq 0 ] || exit 1
