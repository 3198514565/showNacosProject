/**
 * 演示数据，字段与后端 /api/monitor/services 的 data 完全一致。
 */
export function mockOverview() {
  return {
    available: true,
    message: null,
    namespace: '',
    group: 'DEFAULT_GROUP',
    totalServices: 4,
    upServices: 3,
    downServices: 1,
    updatedAt: new Date().toISOString(),
    services: [
      {
        name: 'payment-service',
        groupName: 'DEFAULT_GROUP',
        instanceCount: 1,
        healthyCount: 0,
        status: 'DOWN',
        instances: [
          {
            instanceId: '192.168.1.14#8084#DEFAULT#DEFAULT_GROUP@@payment-service',
            ip: '192.168.1.14',
            port: 8084,
            healthy: false,
            enabled: true,
            clusterName: 'DEFAULT',
            weight: 1.0,
          },
        ],
      },
      {
        name: 'order-service',
        groupName: 'DEFAULT_GROUP',
        instanceCount: 2,
        healthyCount: 2,
        status: 'UP',
        instances: [
          {
            instanceId: '192.168.1.11#8081#DEFAULT#DEFAULT_GROUP@@order-service',
            ip: '192.168.1.11',
            port: 8081,
            healthy: true,
            enabled: true,
            clusterName: 'DEFAULT',
            weight: 1.0,
          },
          {
            instanceId: '192.168.1.12#8081#DEFAULT#DEFAULT_GROUP@@order-service',
            ip: '192.168.1.12',
            port: 8081,
            healthy: true,
            enabled: true,
            clusterName: 'DEFAULT',
            weight: 1.0,
          },
        ],
      },
      {
        name: 'stock-service',
        groupName: 'DEFAULT_GROUP',
        instanceCount: 2,
        healthyCount: 2,
        status: 'UP',
        instances: [
          {
            instanceId: '192.168.1.11#8082#DEFAULT#DEFAULT_GROUP@@stock-service',
            ip: '192.168.1.11',
            port: 8082,
            healthy: true,
            enabled: true,
            clusterName: 'DEFAULT',
            weight: 1.0,
          },
          {
            instanceId: '192.168.1.13#8082#DEFAULT#DEFAULT_GROUP@@stock-service',
            ip: '192.168.1.13',
            port: 8082,
            healthy: true,
            enabled: true,
            clusterName: 'DEFAULT',
            weight: 1.0,
          },
        ],
      },
      {
        name: 'account-service',
        groupName: 'DEFAULT_GROUP',
        instanceCount: 1,
        healthyCount: 1,
        status: 'UP',
        instances: [
          {
            instanceId: '192.168.1.12#8083#DEFAULT#DEFAULT_GROUP@@account-service',
            ip: '192.168.1.12',
            port: 8083,
            healthy: true,
            enabled: true,
            clusterName: 'DEFAULT',
            weight: 1.0,
          },
        ],
      },
    ],
  }
}
