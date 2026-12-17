#!/bin/zsh
# Runs one project twice with the jar, on fresh copies of its kept clone, under two identity hashes of the JVM, and
# compares the outputs: two_hash_check.sh <id> <jar> <label> <config> [<new-tests file>]
# The runs are made by selection_ab.sh with the labels <label>-h2 (constant identity hash: JVM options
# -XX:+UnlockExperimentalVMOptions -XX:hashCode=2) and <label>-other (the JVM options of TWO_HASH_OTHER when it is set
# and not empty, by default -XX:+UnlockExperimentalVMOptions -XX:hashCode=0: identity hashes from a random number
# generator, other ones at each start, so that the check can be repeated with new orders; the default identity hash
# of the JVM has a fixed seed and gives the same hashes at each start). The folders tmp/gen/ab/<label>-h2/<id> and
# ...-other/<id> must not exist. Then every file of oracles-census, raw-oracles-dataset-training,
# raw-tokens-dataset-training, test-normalize and test-split of the two outputs is compared with cmp (a file of one
# side only is a difference). The statistics-* folders are not compared (their files hold the label in absolute
# paths). Prints the options of the two sides, one line per file that differs and one summary line per folder (files
# compared, files equal); exit 0 only when all files compared are equal and the census was among them, 1 otherwise,
# 2 on a usage error, when the options of the second side hold hashCode=2 (checked before any run), or when a stage
# of a run failed. An empty dataset folder on both sides is allowed and said on its line (a project without eligible
# oracle has a census and no dataset), except raw-tokens-dataset-training: empty on both sides it is allowed only when
# raw-oracles-dataset-training is empty on both sides too, otherwise FAIL.
if [ $# -lt 4 ] || [ $# -gt 5 ]; then
    echo "usage: two_hash_check.sh <id> <jar> <label> <config> [<new-tests file>]" >&2
    exit 2
fi
id=$1; jar=$2; label=$3; config=$4; newtests=$5
M=/Users/usi/repositories/tracto/scripts/symbolic-module
# TWO_HASH_TEST_SELECTION_AB and TWO_HASH_TEST_AB_DIR (the runner and the folder of its runs) are for the tests of this
# script only
SELECTION_AB=${TWO_HASH_TEST_SELECTION_AB:-$M/tools/gen/selection_ab.sh}
AB_DIR=${TWO_HASH_TEST_AB_DIR:-$M/tmp/gen/ab}
H2_OPTS="-XX:+UnlockExperimentalVMOptions -XX:hashCode=2"
OTHER_OPTS="${TWO_HASH_OTHER:--XX:+UnlockExperimentalVMOptions -XX:hashCode=0}"
# The second side must not use the constant identity hash of the first: the check would compare it with itself
for o in ${=OTHER_OPTS}; do
    [[ $o == *hashCode=2 ]] && { echo "TWO_HASH_OTHER gives $o, the constant identity hash of the first side: the two sides must use different identity hashes" >&2; exit 2; }
done
export JAVA_HOME=/Users/usi/repositories/tracto/scripts/utils/resources/sdkman/candidates/java/21.0.6-amzn
[ -n "$newtests" ] && newtests=${newtests:A}
for l in $label-h2 $label-other; do
    [ -e $AB_DIR/$l/$id ] && { echo "$AB_DIR/$l/$id exists: use another label" >&2; exit 2; }
done
echo "$label-h2: JVM options $H2_OPTS; $label-other: JVM options $OTHER_OPTS"
JVM_OPTS="$H2_OPTS" $SELECTION_AB $id ${jar:A} $label-h2 ${config:A} $newtests || { echo "$id $label-h2: run failed" >&2; exit 2; }
JVM_OPTS="$OTHER_OPTS" $SELECTION_AB $id ${jar:A} $label-other ${config:A} $newtests || { echo "$id $label-other: run failed" >&2; exit 2; }
A=$AB_DIR/$label-h2/$id/output
B=$AB_DIR/$label-other/$id/output
total=0; equal=0; tokens_missing=0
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
    [ $folder = oracles-census ] && census_equal=$e && census_n=$n
    [ $folder = raw-oracles-dataset-training ] && oracles_n=$n
    if [ $n -eq 0 ] && [ $folder = raw-tokens-dataset-training ] && [ ${oracles_n:-0} -gt 0 ]; then
        tokens_missing=1
        echo "FAIL $folder: no file on either side, while raw-oracles-dataset-training has $oracles_n files"
    elif [ $n -eq 0 ]; then echo "EMPTY $folder: no file on either side"; elif [ $n -eq $e ]; then echo "PASS $folder: $n files compared, $e equal"; else echo "FAIL $folder: $n files compared, $e equal"; fi
    total=$((total + n)); equal=$((equal + e))
done
[ ${census_n:-0} -gt 0 ] && [ ${census_equal:-0} -eq $census_n ] || { echo "FAIL: the census was not compared (or differs): $total files compared, $equal equal"; exit 1; }
[ $tokens_missing -eq 0 ] || { echo "FAIL: no tokens dataset on either side for an oracles dataset: $total files compared, $equal equal"; exit 1; }
[ $total -gt 0 ] && [ $total -eq $equal ] || { echo "FAIL: $total files compared, $equal equal"; exit 1; }
echo "PASS: $total files compared, $equal equal"
