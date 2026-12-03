pipeline {
    agent any

    environment {
        DOCKER_IMAGE = "kobo67/true-shuffle:footballupdater"
        WEB_FETCHER_IMAGE = "kobo67/true-shuffle:web-fetcher"
        FACE_SIDECAR_IMAGE = "kobo67/true-shuffle:face-sidecar"
        DOCKER_CREDENTIALS_ID = 'ebada74c-369a-4159-b094-49de68784b7b'
        GITHUB_CREDENTIALS = 'github-private-credentials'
    }

    options {
        buildDiscarder(logRotator(numToKeepStr: '10', artifactNumToKeepStr: '10'))
    }

    stages {
        stage('Checkout') {
            steps {
                git branch: 'master', url: 'https://github.com/This-Is-Ko/football-updater'

                // Private fonts
                dir('extras') {
                    git branch: 'main', credentialsId: env.GITHUB_CREDENTIALS, url: 'https://github.com/This-Is-Ko/football-updater-extras'
                }
            }
        }

        stage('Prepare Extras') {
            steps {
                sh 'mkdir -p src/main/resources/fonts/'
                sh 'cp extras/fonts/* src/main/resources/fonts/'
                // Prod config is not baked in: compose mounts it at /config on the VM.
                // Remove the copy earlier builds left in this workspace (it is gitignored, so checkout keeps it)
                sh 'rm -f src/main/resources/application-prod.properties'
            }
        }

        stage('Set Executable Permissions') {
            steps {
                sh 'chmod +x ./gradlew'
            }
        }

        stage('Build Spring Boot Jar') {
            steps {
                sh './gradlew clean bootJar -PjarName=app'
            }
        }

        stage('Test Docker') {
            steps {
                sh 'docker --version'
            }
        }

        stage('Build images') {
            steps {
                script {
                    docker.build(env.DOCKER_IMAGE)

                    // web-fetcher (curl_cffi proxy for Sofascore)
                    if (fileExists('web-fetcher/Dockerfile')) {
                        docker.build(env.WEB_FETCHER_IMAGE, 'web-fetcher')
                    } else {
                        echo 'web-fetcher/ not in this commit, skipping its image'
                    }

                    // face-sidecar (InsightFace, model baked in at build time)
                    if (fileExists('face-sidecar/Dockerfile')) {
                        docker.build(env.FACE_SIDECAR_IMAGE, 'face-sidecar')
                    } else {
                        echo 'face-sidecar/ not in this commit, skipping its image'
                    }
                }
            }
        }

        stage('Push images') {
            steps {
                script {
                    docker.withRegistry('', env.DOCKER_CREDENTIALS_ID) {
                        docker.image(env.DOCKER_IMAGE).push()
                        if (fileExists('web-fetcher/Dockerfile')) {
                            docker.image(env.WEB_FETCHER_IMAGE).push()
                        }
                        if (fileExists('face-sidecar/Dockerfile')) {
                            docker.image(env.FACE_SIDECAR_IMAGE).push()
                        }
                    }
                }
            }
        }
    }

    post {
        success {
            echo 'Build and push successful!'
        }
        failure {
            echo 'Build or push failed.'
        }
    }
}
