(ns cljjev.validate-test
  (:require [clojure.test :refer :all]
            [cljjev.validate :as validate]))

(deftest shapes
  (is (= [] (validate/structure "(defn f [x] (let [y x] y))")))
  (is (seq (validate/structure "(defn f [x] (inc x)")))
  (is (seq (validate/structure "(let (y 1) y)")))
  (is (seq (validate/structure "(defn f (x) x)")))
  (is (seq (validate/structure "(if-let [a 1 b 2] a b)")))
  (is (seq (validate/structure "(cond a 1 b)"))))

(deftest cond-and-if-let-run
  (when (validate/runtime)
    (let [source (str "(defn sign [x] (cond (< x 0) -1 (> x 0) 1 :else 0))\n"
                      "(defn f [xs] (if-let [x (first xs)] x 0))")
          results (validate/run-tests source ["(= -1 (sign -5))" "(= 0 (sign 0))"
                                              "(= 0 (f []))" "(= 4 (f [4]))"])]
      (is (= [] (validate/structure source)))
      (is (every? :ok results)))))

(deftest failing-test-reports-both-values
  (when (validate/runtime)
    (let [[r] (validate/run-tests "(defn f [x] x)" ["(= 2 (f 1))"])]
      (is (not (:ok r)))
      (is (= "FAIL expected 2, got 1" (:detail r))))))

(deftest a-function-may-be-named-want-or-got
  (when (validate/runtime)
    (is (every? :ok (validate/run-tests "(defn want [x] (+ x 1)) (defn got [x] x)"
                                        ["(= 3 (want 2))" "(= 2 (got 2))"])))))
