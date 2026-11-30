# 1  free the port, then build the jar and start it in the background
killall -9 java
mvn -q clean package -DskipTests && nohup java -jar target/tactical-core-0.1.0.jar > tactical.log 2>&1 &

# 2  wait for the port instead of guessing a sleep: health answers when it is ready
until curl -sf http://localhost:8080/api/health > /dev/null; do sleep 1; done

# 3  the wikipedia chunks, when there are any: put the enwiki_namespace_0_0000* files into
#    sample-data/wikipedia first, then post every one of them into a single index. Skip this
#    block while the folder holds only its README - it then says so and exits 1
bash scripts/import-wikipedia.sh;

bash scripts/import-personas.sh;

bash scripts/import-samples.sh;

##bash scripts/test-pipelines.sh;

#bash scripts/verify.sh;

bash scripts/test.sh;
# 4  every script, in the order they depend on each other: the personas, then the sample
#    documents, then the whole pipeline twice, then the eighteen sample pipelines on their own
#bash scripts/import-personas.sh;
#bash scripts/import-samples.sh;
#
