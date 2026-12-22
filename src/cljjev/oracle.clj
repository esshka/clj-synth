(ns cljjev.oracle
  "Jev's sure answers as more tests. One request asks what the function of a spec returns
  for fixed inputs, and an answer Jev is sure of becomes a test. Two tests judge poorly:
  (first (rest xs)) fits both tests of the largest number in xs."
  (:require [clojure.string :as str]
            [cljjev.catalog :as catalog]
            [cljjev.env :as env]
            [cljjev.generate :as g]
            [cljjev.jev :as jev]
            [cljjev.validate :as validate]))

(set! *warn-on-reflection* true)

;; an answer below this is no test
(def ^:private sure 0.9)
;; in a second look, Jev's first answer stands at this or more
(def ^:private backed 0.5)
;; values a number question offers, beside the numbers of the spec's own tests
(def ^:private offered (range -1 41))

;; argument texts by the kinds of the parameters, which the spec's tests fix.
;; ponytail: a fixed list for each signature seen so far; other signatures get no questions
(def ^:private inputs
  {["num"] (mapv str (range 13))
   ["seq"] ["[]" "[1]" "[1 2 3]" "[3 1 2]" "[2 2]" "[4 0 5]" "[-1 2]"]
   ["num" "num"] ["1 1" "2 3" "3 2" "4 6" "6 4" "5 0" "0 5" "7 7" "2 8" "9 3"]
   ["num" "seq"] ["2 [1 2 3]" "0 [1 2]" "1 [3 1 2]" "3 [2 2]" "2 [4 0 5]" "5 [1]"]
   ["seq" "num"] ["[1 2 3] 0" "[1 2 3] 2" "[4 0 5] 1" "[7] 0"]
   ["seq" "seq"] ["[1 2] [3 4]" "[2] [3]" "[] []" "[1 1 1] [2 2 2]" "[0 5] [5 0]"]
   ["num" "num" "num"] ["5 0 10" "-3 0 10" "12 0 10" "3 1 4" "0 1 4" "9 1 4"]})

(defn- value
  "Returns the text of the value Jev is sure of, or nil. A number must be one of options:
  the text becomes code."
  [returns options answer]
  (if (= returns "bool")
    (let [p (get answer "noul" 0.5)]
      (cond (>= p sure) "true" (<= p (- 1 sure)) "false" :else nil))
    (let [choice (get answer "choice")]
      (when (and (contains? options choice) (not= choice "other")
                 (>= (get-in answer ["probabilities" choice] 0) sure))
        choice))))

(defn sure-tests
  "Returns test forms for the function of spec, one for each fixed input whose value Jev is
  sure of. It makes one request to policy, and none for a function it cannot ask about.
  ponytail: a function that returns a collection gets no tests, since its value is not one
  of a few options."
  [spec policy]
  (let [pools (env/extract spec [])
        name (first (:names pools))
        returns (get-in pools [:returns name])
        call #(str "(" name " " % ")")
        tests (str/join " " (:tests pools))
        ;; an input the spec already tests needs no question
        asked (remove #(str/includes? tests (call %)) (inputs (get-in pools [:param-kinds name])))]
    (if-not (and (seq asked) (#{"bool" "num"} returns))
      []
      (let [numbers (map parse-long (re-seq #"-?\d+" tests))
            values (for [n (sort (distinct (concat offered numbers)))] [(str n) (str n)])
            options (catalog/ordered (concat values [["other" "another number"]]))
            question (fn [input]
                       (if (= returns "bool")
                         {:type "noul" :instructions (str "Is " (call input) " true?")}
                         {:type "choice" :criteria options
                          :instructions (str "What number is " (call input) "?")}))
            answers (policy {:function name :meaning (:prose pools) :examples (:tests pools)}
                            (catalog/ordered (map (juxt identity question) asked)))]
        (vec (for [input asked
                   :let [v (value returns options (get answers input))]
                   :when v]
               (str "(= " v " " (call input) ")")))))))

(defn- about [spec]
  (let [pools (env/extract spec [])]
    {:function (first (:names pools)) :meaning (:prose pools) :examples (:tests pools)}))

(defn- call-of [test]
  (second (re-find #"^\(= \S+ (.+)\)$" test)))

(defn- failed-on-jev
  "Returns the failed results of outcome's best program when each is one of Jev's tests."
  [outcome asked]
  (let [failed (remove :ok (:results (g/best outcome)))]
    (when (every? (set asked) (map :test failed))
      failed)))

(defn- without
  "Returns outcome with tests out of its best program's results and in :dropped."
  [outcome tests]
  (if (empty? tests)
    outcome
    (let [at (.indexOf ^java.util.List (:attempts outcome) (g/best outcome))]
      (-> outcome
          (update :dropped (fnil into []) tests)
          (update-in [:attempts at :results] (fn [rs] (vec (remove #((set tests) (:test %)) rs))))))))

(defn- domain-look
  "Drops the tests on which the best program gives an error and whose input Jev says is not
  of the kind the spec's examples show: (= 0 (choose 4 6)) when every example has k at most n."
  [outcome spec asked policy]
  (let [errors (filter #(str/starts-with? (:detail %) "ERROR") (failed-on-jev outcome asked))]
    (if (empty? errors)
      outcome
      (let [question (fn [test]
                       {:type "noul"
                        :instructions (str "Is " (call-of test) " an input of the same kind as the "
                                           "calls in `examples`? Answer no when it breaks a "
                                           "condition that every example meets.")})
            answers (policy (about spec)
                            (catalog/ordered (map (juxt :test (comp question :test)) errors)))]
        (without (update outcome :calls inc)
                 (for [{:keys [test]} errors :when (< (get-in answers [test "noul"] 1.0) backed)] test))))))

(defn- two-answers
  "The question that shows two numbers given for call."
  [call a b]
  {:type "choice"
   :instructions (str "Two answers were given for " call ". Which number is it?")
   :criteria (catalog/ordered (concat (for [n (sort [(parse-long a) (parse-long b)])] [(str n) (str n)])
                                      [["other" "another number"]]))})

(defn- value-look
  "Drops the one number test the best program fails when Jev, shown the program's number
  beside its own, no longer backs its first answer, as with (= 35 (square-sum 5))."
  [outcome spec asked policy]
  (let [failed (failed-on-jev outcome asked)
        {:keys [test detail]} (first failed)
        [_ first-answer got] (some->> detail (re-find #"^FAIL expected (-?\d+), got (-?\d+)$"))]
    (if-not (and (= 1 (count failed)) got)
      outcome
      (let [answer (get (policy (about spec) {"look" (two-answers (call-of test) first-answer got)})
                        "look")]
        (without (update outcome :calls inc)
                 (when (< (get-in answer ["probabilities" first-answer] 0.0) backed) [test]))))))

(defn- or-stopped
  "Returns (look outcome), or outcome with :stopped, the error message, when Jev fails in
  it. An outcome that is already stopped gets no look."
  [outcome look]
  (if (:stopped outcome)
    outcome
    (try
      (look outcome)
      (catch clojure.lang.ExceptionInfo e
        (if (jev/jev-error? e)
          (assoc outcome :stopped (ex-message e))
          (throw e))))))

(defn second-look
  "Returns outcome with the tests of asked, Jev's tests, that do not hold up taken out of the
  best program's results and listed in :dropped; one wrong test fails a right program. It
  looks only when the best program passes every test of the spec, and makes one request for
  each look it takes.
  ponytail: no look at a wrong yes or no, which has no second answer to show; and the
  search has spent its tries by now, so look inside the search if this fires often."
  [outcome spec asked policy]
  (-> outcome
      (or-stopped #(domain-look % spec asked policy))
      (or-stopped #(value-look % spec asked policy))))

(defn calls
  "Returns a call of the function of spec for each fixed input of its signature."
  [spec]
  (let [pools (env/extract spec [])
        name (first (:names pools))]
    (mapv #(str "(" name " " % ")") (inputs (get-in pools [:param-kinds name])))))

(defn- numbers
  "Returns what code gives for each of calls, as text, nil where it is not a number."
  [sources code calls]
  (for [r (validate/run-tests (str sources (g/source {:code code}))
                              (map #(str "(= :cljjev/none " % ")") calls))]
    (second (re-find #"^FAIL expected :cljjev/none, got (-?\d+)$" (:detail r)))))

(defn- cut-look
  [outcome spec policy sources calls]
  (let [best (g/best outcome)
        differ (when (:from best)
                 (take 3 (for [[call before after] (map vector calls
                                                        (numbers sources (:from best) calls)
                                                        (numbers sources (:code best) calls))
                               :when (and before after (not= before after))]
                           [call before after])))]
    (if (empty? differ)
      outcome
      (let [answers (policy (about spec)
                            (catalog/ordered (for [[call before after] differ]
                                               [call (two-answers call before after)])))
            backs (fn [pick] (count (filter (fn [[call & pair]]
                                              (>= (get-in answers [call "probabilities" (pick pair)] 0.0) backed))
                                            differ)))
            at (.indexOf ^java.util.List (:attempts outcome) best)]
        (cond-> (update outcome :calls inc)
          (> (backs first) (backs second))
          (-> (assoc :uncut true)
              (update-in [:attempts at] assoc :code (:from best))))))))

(defn shrink-look
  "Returns outcome with the best program put back to its code before shrink, and :uncut
  true, when the two give different numbers for some of calls and Jev backs the numbers
  from before the cut more often. Shrink cuts what the tests do not need, and weak tests do
  not need the max in (max largest (collatz up)). sources holds the functions the program
  calls; at most three calls are asked, in one request. When Jev fails, outcome comes back
  with :stopped."
  [outcome spec policy sources calls]
  (or-stopped outcome #(cut-look % spec policy sources calls)))
