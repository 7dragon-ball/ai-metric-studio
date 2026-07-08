pipeline {
    agent none

    triggers {
        pollSCM('H/5 * * * *')
    }

    options {
        disableConcurrentBuilds()
        timeout(time: 90, unit: 'MINUTES')
    }

    parameters {
        choice(
            name: 'BUILD_ARCH',
            choices: ['both', 'x86', 'arm'],
            description: '选择构建架构'
        )
    }

    stages {
        stage('Parallel Build') {
            parallel {
                stage('Build x86') {
                    when {
                        anyOf {
                            expression { params.BUILD_ARCH == 'both' }
                            expression { params.BUILD_ARCH == 'x86' }
                        }
                    }
                    agent { label 'node_linux_x86' }
                    steps {
                        script {
                            checkout scm
                            sh 'chmod +x jenkins.sh'
                            sh './jenkins.sh'
                        }
                    }
                    post {
                        failure {
                            echo 'x86 构建失败，请检查日志'
//                             sendFailureNotification('x86')
                        }
                    }
                }

                stage('Build ARM') {
                    when {
                        anyOf {
                            expression { params.BUILD_ARCH == 'both' }
                            expression { params.BUILD_ARCH == 'arm' }
                        }
                    }
                    agent { label 'node_linux_arm' }
                    steps {
                        script {
                            checkout scm
                            sh 'chmod +x jenkins.sh'
                            sh './jenkins.sh'
                        }
                    }
                    post {
                        failure {
                            echo 'ARM 构建失败，请检查日志'
//                             sendFailureNotification('arm')
                        }
                    }
                }
            }
        }
    }
}

def sendFailureNotification(String arch) {
    def msg = [
        '### **<font color=#FF0000>构建失败 ⚠️⚠️⚠️</font>**',
        "- **项目：** ${env.JOB_NAME}",
        "- **构建号：** ${env.BUILD_NUMBER}",
        "- **架构：** ${arch}",
        "- **地址：** [点击查看 Jenkins 详情](${env.BUILD_URL})",
    ].join('\n')
    withCredentials([string(credentialsId: 'dingtalk-notification-token', variable: 'DINGTALK_TOKEN')]) {
        def payload = [
            msgtype: 'markdown',
            markdown: [
                title: "构建失败 - ${env.JOB_NAME}",
                text: msg,
            ],
        ]
        httpRequest(
            url: 'https://oapi.dingtalk.com/robot/send?access_token=' + DINGTALK_TOKEN,
            contentType: 'APPLICATION_JSON',
            httpMode: 'POST',
            requestBody: groovy.json.JsonOutput.toJson(payload)
        )
    }
}
