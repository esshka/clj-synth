(ns cljjev.like-test
  (:require [clojure.string :as str]
            [clojure.test :refer :all]
            [cljjev.batch :refer [run-batch]]
            [cljjev.cli :as cli]
            [cljjev.generate :as g]
            [cljjev.like :as like]
            [cljjev.tree :refer [read-all]]
            [cljjev.validate :refer [runtime]])
  (:import (java.io File StringWriter)))

(set! *warn-on-reflection* true)

(def largest-spec "largest number in xs (= 5 (largest [1 5 3])) (= 9 (largest [2 9 4]))")
(def largest '[(defn largest [xs] (reduce max (first xs) xs))])

(defn- arguments [calls]
  (map (comp rest first read-all) calls))

(deftest inputs-follow-the-examples
  (testing "same calls every time, of the arity and kinds in the tests"
    (is (= (like/inputs largest-spec []) (like/inputs largest-spec [])))
    (is (every? (fn [[xs & more]] (and (nil? more) (vector? xs) (every? nat-int? xs)))
                (arguments (like/inputs largest-spec [])))))
  (testing "numbers below 0 only when an example has one"
    (are [below? spec] (= below? (boolean (some neg? (flatten (arguments (like/inputs spec []))))))
      false "f of n (= 1 (f 1))"
      true "f of n (= 1 (f -1))"
      true "f of xs (= 1 (f [2 -1]))"))
  (testing "quoted lists, nested vectors, huge numbers, no fixed arity, no arguments"
    (are [ok? spec] (ok? (like/inputs spec []))
      #(> (count %) 20) "f of xs (= 1 (f '(1 2)))"
      #(> (count %) 20) "f of xs (= 1 (f [[1 2] [3]]))"
      #(> (count %) 20) "f of n (= 1 (f 99999999999999999999))"
      empty? "f of n (= 1 (f 1)) (= 1 (f 1 2))"
      empty? "f gives one (= 1 (f))")))

(deftest cases-hold-the-values-of-the-reference
  (when (runtime)
    (testing "lists, symbols and an input that never ends"
      (is (every? #(str/starts-with? % "(= [") (like/cases '[(defn sq [xs] (map #(* % %) xs))]
                                                           "sq of xs (= [1 4] (sq [1 2]))" [])))
      (is (every? #(str/starts-with? % "(= (quote [a") (like/cases '[(defn tag [n] (list 'a n))]
                                                                   "tag n (= ['a 1] (tag 1))" [])))
      (let [found (like/cases '[(defn down [n] (loop [x n] (if (= x 1) 1 (recur (dec x)))))]
                              "down n (= 1 (down 5))" [])]
        (is (seq found))
        (is (not-any? #(str/includes? % "(down 0)") found))))
    (testing "every case is a test the reference passes"
      (let [found (like/cases largest largest-spec [])]
        (is (= 100 (count found)))
        (is (nil? (like/mismatch found [] (pr-str (first largest)))))))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"the reference fails \(= 5"
                          (like/cases '[(defn largest [xs] (first xs))] largest-spec [])))))

(deftest a-program-that-only-fits-the-tests-is-a-mismatch
  (when (runtime)
    (let [found (like/cases largest largest-spec [])]
      (is (false? (:ok (like/mismatch found [] "(defn largest [xs] (first (rest xs)))"))))
      (testing "a program may call solved functions"
        (is (nil? (like/mismatch found [{:tree '(defn big [a b] (max a b)) :source "(defn big [a b] (max a b))"}]
                                 "(defn largest [xs] (reduce big (first xs) xs))")))))
    (testing "more steps than a batch run allows is not a wrong value"
      (is (nil? (like/mismatch ["(= 6765 (fib 20))"] []
                               "(defn fib [n] (if (< n 2) n (+ (fib (- n 1)) (fib (- n 2)))))"))))))

(deftest a-mismatch-becomes-a-test-of-the-next-search
  (when (runtime)
    (let [found (like/cases largest largest-spec [])
          right "(defn largest [xs] (reduce max (first xs) xs))"
          wrong "(defn largest [xs] (first (rest xs)))"
          outcome (fn [code & [from]] {:attempts [{:code code :from from :results [{:ok true}]}]})
          run (fn [& outcomes]
                (let [left (atom outcomes) seen (atom []) logged (atom [])
                      out (like/solve (fn [tests]
                                        (swap! seen conj tests)
                                        (ffirst (swap-vals! left rest)))
                                      found [] #(swap! logged conj %))]
                  [out @seen (mapv :test @logged)]))]
      (testing "wrong, then right"
        (let [[out [t1 t2] logged] (run (outcome wrong) (outcome right))]
          (is (= 100 (:agreed out)))
          (is (= 5 (count t1)))
          (is (= t2 (into t1 logged)))))
      (testing "wrong three times: the best program is failed"
        (let [[out seen] (run (outcome wrong) (outcome wrong) (outcome wrong))]
          (is (= 3 (count seen)))
          (is (not (g/passed? out)))
          (is (nil? (:agreed out)))))
      (testing "a cut that made the program wrong is undone with no new search"
        (let [[out seen] (run (outcome wrong right))]
          (is (= right (:code (g/best out))))
          (is (= 1 (count seen))))))))

(deftest a-reference-may-have-many-arities
  (when (runtime)
    (is (= [[true]] (map #(map :ok %) (run-batch ['(defn f ([a] (f a 1)) ([a b] (+ a b)))] ["(= 3 (f 2))"]))))))

(defn- run-with
  "Returns [exit-code stdout stderr] of the command line with text as the reference file."
  [text & args]
  (let [file (File/createTempFile "cljjev-like" ".clj")
        out (StringWriter.)
        err (StringWriter.)]
    (try
      (spit file text)
      [(binding [*out* out *err* err] (cli/run (into ["--mock" "--like" (.getPath file)] args)))
       (str out) (str err)]
      (finally (.delete file)))))

(deftest the-command-line-takes-a-reference
  (when (runtime)
    (testing "a file with an ns form, a helper and an alias"
      (let [[code _ err] (run-with (str "(ns slow.core (:require [clojure.string :as str]))"
                                        "(defn- one [] (count (str/trim \" a \")))"
                                        "(defn add1 [x] (+ x (one)))")
                                   "inc x (= 1 (add1 0)) (= 6 (add1 5))")]
        (is (= 0 code))
        (is (re-find #"agrees with the reference on \d+ inputs" err))))
    (are [message text] (let [[code _ err] (run-with text "inc x (= 1 (add1 0)) (= 6 (add1 5))")]
                          (and (= 2 code) (str/includes? err message)))
      "does not define" "(defn other [x] x)"
      "the reference fails" "(defn add1 [x] x)"
      "cannot read" "(defn add1 [x]")
    (let [err (StringWriter.)]
      (is (= 2 (binding [*err* err] (cli/run ["--mock" "--like" "/no/such.clj" "inc x (= 1 (add1 0))"]))))
      (is (str/includes? (str err) "no reference file")))))
