#!/bin/zsh
# Runs one project twice with the jar, on fresh copies of its kept clone, under the two identity hashes of the JVM, and
# compares the outputs: two_hash_check.sh <id> <jar> <label> <config> [<new-tests file>]
# The runs are made by selection_ab.sh with the labels <label>-h2 (constant identity hash, -XX:hashCode=2) and
# <label>-default (the default identity hash): the folders tmp/gen/ab/<label>-h2/<id> and ...-default/<id> must not
# exist. Then every file of oracles-census, raw-oracles-dataset-training, raw-tokens-dataset-training, test-normalize
# and test-split of the two outputs is compared with cmp (a file of one side only is a difference). The statistics-*
# folders are not compared (their files hold the label in absolute paths). Prints one line per file that differs and
# one summary line per folder (files compared, files equal); exit 0 only when all are equal and at least one file was
# compared, 1 otherwise, 2 on a usage error or when a stage of a run failed.
if [ $# -lt 4 ] || [ $# -gt 5 ]; then
    echo "usage: two_hash_check.sh <id> <jar> <label> <config> [<new-tests file>]" >&2
    exit 2
fi
id=$1; jar=$2; label=$3; config=$4; newtests=$5
M=/Users/usi/repositories/tracto/scripts/symbolic-module
export JAVA_HOME=/Users/usi/repositories/tracto/scripts/utils/resources/sdkman/candidates/java/21.0.6-amzn
[ -n "$newtests" ] && newtests=${newtests:A}
JVM_OPTS="-XX:+UnlockExperimentalVMOptions -XX:hashCode=2" $M/tools/gen/selection_ab.sh $id ${jar:A} $label-h2 ${config:A} $newtests || { echo "$id $label-h2: run failed" >&2; exit 2; }
env -u JVM_OPTS $M/tools/gen/selection_ab.sh $id ${jar:A} $label-default ${config:A} $newtests || { echo "$id $label-default: run failed" >&2; exit 2; }
A=$M/tmp/gen/ab/$label-h2/$id/output
B=$M/tmp/gen/ab/$label-default/$id/output
total=0; equal=0
for folder in oracles-census raw-oracles-dataset-training raw-tokens-dataset-training test-normalize test-split; do
    n=0; e=0
    files=$( { [ -d $A/$folder ] && (cd $A/$folder && find . -type f); [ -d $B/$folder ] && (cd $B/$folder && find . -type f); } | sort -u )
    while IFS= read -r f; do
        [ -n "$f" ] || continue
        n=$((n + 1))
        if [ -f $A/$folder/$f ] && [ -f $B/$folder/$f ] && cmp -s $A/$folder/$f $B/$folder/$f; then
            e=$((e + 1))
        else
            echo "FAIL $folder/${f#./}"
        fi
    done <<< "$files"
    if [ $n -eq 0 ]; then echo "EMPTY $folder: no file"; elif [ $n -eq $e ]; then echo "PASS $folder: $n files compared, $e equal"; else echo "FAIL $folder: $n files compared, $e equal"; fi
    total=$((total + n)); equal=$((equal + e))
done
[ $total -gt 0 ] && [ $total -eq $equal ] || { echo "FAIL: $total files compared, $equal equal"; exit 1; }
echo "PASS: $total files compared, $equal equal"
