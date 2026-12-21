(ns cljjev.plan-test
  (:require [clojure.test :refer [deftest is]]
            [cljjev.test-support :refer [at build fact-keys plan wrap-keys]]
            [cljjev.tree :refer [node-at]]))

(deftest edit-rebuilds-only-its-subtree
  (let [[_ parent] (build fact-keys)
        ;; switch `if test` from <= to =; its two args are asked again, the rest is replayed
        [tree _] (build ["lit:0" "local:n"] (plan parent [((at parent) "if test") "="]))]
    (is (= '(= 0 n) (node-at tree [3 1])))
    (is (= '(* n (factorial (dec n))) (node-at tree [3 3])))))

(deftest swap-moves-whole-argument-subtrees
  (let [[_ parent] (build ["[n]" "-" "lit:1" "call:factorial" "dec" "local:n"])
        i (first (keep-indexed #(when (= "-" (:choice %2)) %1) parent))
        [tree _] (build [] (plan parent [i "swap"]))]
    (is (= '(- (factorial (dec n)) 1) (node-at tree [3])))))

(deftest wrap-keeps-the-old-subtree-as-first-argument
  (let [[_ parent] (build wrap-keys)
        ;; Jev fills only `* b`
        [tree _] (build ["local:n"] (plan parent [((at parent) "if else") "wrap:*"]))]
    (is (= '(* (factorial (dec n)) n) (node-at tree [3 3])))))

(deftest restart-asks-every-later-hole-again
  (let [[_ parent] (build fact-keys)
        ;; `if then` was 1; a plain edit would replay it, a restart asks it again
        [tree _] (build ["local:n" "lit:0" "lit:2" "*" "local:n" "call:factorial" "dec" "local:n"]
                        (plan parent [((at parent) "if test") "restart:="]))]
    (is (= '(if (= n 0) 2 (* n (factorial (dec n)))) (node-at tree [3])))))
