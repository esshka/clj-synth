(ns cljjev.env-test
  (:require [clojure.test :refer [deftest is]]
            [cljjev.env :refer [context extract spec-error? with-library]]
            [cljjev.test-support :refer [fact legal-at]]
            [cljjev.tree :refer [->hole]]))

(deftest tests-fix-name-and-arity
  (let [pools (extract "larger of a and b (= 5 (max2 5 3))" [])
        tree (list 'defn 'max2 (->hole "params" "defn params") (->hole "any" "b"))
        params (legal-at tree [2] (->hole "params" "defn params") pools)]
    (is (= [["max2"] {"max2" 2}] [(:names pools) (:arity pools)]))
    (is (contains? params "[a b]"))
    (is (every? #(= 2 (count (re-seq #"\S+" (subs % 1 (dec (count %)))))) (keys params)))))

(deftest test-values-type-the-params
  (let [pools (extract "dot product of xs and ys (= 32 (dot [1 2 3] [4 5 6])) (= 0 (dot [] []))" [])
        tree '(defn dot [xs ys] (* x (let [ys 1] y)))]
    (is (= ["seq" "seq"] (get-in pools [:param-kinds "dot"])))
    ;; a vector never fills a number slot
    (is (not (contains? (legal-at tree [3 1] (->hole "num" "* b") pools) "local:xs")))
    ;; the let rebinds ys, so its test type no longer applies
    (is (contains? (legal-at tree [3 2 2] (->hole "num" "t") pools) "local:ys"))))

(deftest let-init-does-not-see-its-own-name
  (let [tree (fact (list 'let ['x (->hole "any" "i") 'y (->hole "any" "j")] 'y))]
    (is (not (some #{"x"} (:locals (context tree [3 1 1])))))
    (is (some #{"x"} (:locals (context tree [3 1 3]))))))

(deftest if-let-name-only-in-then
  (let [tree (fact (list 'if-let ['x (->hole "any" "i")] (->hole "any" "t") (->hole "any" "e")))
        binding (legal-at tree [3 1] (->hole "bindings" "if-let binding"))]
    (is (not (some #{"x"} (:locals (context tree [3 1 1])))))
    (is (some #{"x"} (:locals (context tree [3 2]))))
    (is (not (some #{"x"} (:locals (context tree [3 3])))))
    (is (every? #(not (re-find #" " %)) (keys binding)))))

(deftest cond-branches-are-tail-tests-are-not
  (let [tree (fact '(cond t1 v1 t2 v2 :else v3))]
    (is (= [false true false true false true]
           (for [i (range 1 7)] (:tail (context tree [3 i])))))))

(defn- spec-error [f]
  (try
    (f)
    nil
    (catch clojure.lang.ExceptionInfo e
      (when (spec-error? e) (ex-message e)))))

(deftest brackets-in-strings-and-prose-hide-no-test
  (is (= ["(= false (balanced? \"(\"))" "(= true (balanced? \"()\"))"]
         (:tests (extract "is s balanced (= false (balanced? \"(\")) (= true (balanced? \"()\"))" []))))
  (is (= ["(= 1 (f \\())"] (:tests (extract "x (= 1 (f \\())" []))))
  (is (= ["(= 2 (f 1))"] (:tests (extract "a smiley :( then x (= 2 (f 1))" []))))
  (is (= ["(=\n 2 (f 1))"] (:tests (extract "x (=\n 2 (f 1))" []))))
  ;; the inner form is not a test of its own
  (is (= [] (:tests (extract "x (not (= 1 (f 2)))" [])))))

(deftest unusable-tests-are-errors
  (is (re-find #"not closed" (spec-error #(extract "x (= 3 (f 2)" []))))
  (is (re-find #"bad test form" (spec-error #(extract "x" ["(= 3 (f 2)"]))))
  (is (re-find #"bad test form" (spec-error #(extract "x (= 3 (f 08))" []))))
  (is (re-find #"got 2" (spec-error #(extract "x" ["(= 1 (f 1)) (= 2 (f 2))"]))))
  (is (re-find #"got 0" (spec-error #(extract "x" [""])))))

(deftest literal-words-are-not-names
  (let [pools (extract "return true or false, else nil, for x" [])]
    (is (not-any? #{"true" "false" "nil"} (concat (:locals pools) (:names pools))))))

(deftest leading-zeros-are-decimal
  (let [lits (set (map first (:lits (extract "add 010 and 08 and -07 to x" []))))]
    (is (every? lits ["10" "8" "-7"]))
    (is (not-any? lits ["010" "08" "-07"]))))

(deftest a-core-call-around-the-function-is-not-its-name
  (is (= ["squares"] (:names (extract "squares (= [1 4] (vec (squares 2)))" []))))
  (is (= ["f"] (:names (extract "x (= \"a\" (clojure.string/trim (f 1)))" []))))
  ;; a core name is the function when the tests call nothing else
  (is (= ["reverse"] (:names (extract "x (= [2 1] (reverse [1 2]))" [])))))

(deftest a-name-of-the-library-is-not-defined-again
  (is (re-find #"already defines f"
               (spec-error #(with-library (extract "x (= 1 (f 1))" []) [{:name "f"}])))))
