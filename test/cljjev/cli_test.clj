(ns cljjev.cli-test
  (:require [clojure.string :as str]
            [clojure.test :refer :all]
            [cljjev.cli :as cli]
            [cljjev.policy :refer [mock-policy]]
            [cljjev.validate :refer [runtime]])
  (:import (java.io StringWriter)))

(set! *warn-on-reflection* true)

(defn- run
  "Returns [exit-code stderr] of the command line args."
  [& args]
  (let [err (StringWriter.)]
    [(binding [*out* (StringWriter.) *err* err] (cli/run args)) (str err)]))

(deftest bad-input-exits-with-2-and-says-why
  (are [message args] (let [[code err] (apply run "--mock" args)]
                        (and (= 2 code) (str/includes? err message)))
    "above 0" ["--tries" "abc" "inc x (= 2 (f 1))"]
    "above 0" ["--max-steps" "0" "inc x (= 2 (f 1))"]
    "bad test form" ["--test" "(= 3 (f 2)" "inc x (= 2 (f 1))"]
    "not closed" ["inc x (= 2 (f 1)"]
    "expected a SPEC" []))

(deftest a-second-spec-of-the-same-function-is-an-error
  (when (runtime)
    (let [[code err] (run "--mock" "inc x (= 1 (f 0)) (= 6 (f 5))" "add one to x (= 1 (f 0)) (= 6 (f 5))")]
      (is (= 2 code))
      (is (str/includes? err "already defines f")))))

(deftest every-question-is-counted
  (when (runtime)
    (let [asked (atom 0)
          mock (mock-policy)]
      (with-redefs [cli/policy (fn [_] (fn [state questions]
                                         (swap! asked inc)
                                         (mock state questions)))]
        ;; the first spec is searched twice
        (let [[_ err] (run "--sure" "--plan" "--tries" "1"
                           "is n a prime number (= true (prime? 7)) (= false (prime? 9)) (= true (prime? 2))"
                           "add a and b (= 3 (add2 1 2)) (= 9 (add2 4 5))")]
          (is (str/includes? err "searching once more"))
          (is (= @asked (reduce + (map (comp parse-long second)
                                       (re-seq #"API calls: (\d+)" err))))))))))

(deftest a-jev-failure-prints-the-best-program-and-exits-with-2
  (when (runtime)
    (let [mock (mock-policy)
          ;; Score comes after the first program
          down (fn [state questions]
                 (if (contains? questions "prod")
                   (mock state questions)
                   (throw (ex-info "HTTP 503" {:type :cljjev.jev/error}))))]
      (with-redefs [cli/policy (constantly down)]
        (let [[code err] (run "text of n (= \"zz\" (f 1)) (= \"yy\" (f 2))")]
          (is (= 2 code))
          (is (str/includes? err "best program so far: HTTP 503")))))))
